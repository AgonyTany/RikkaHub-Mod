package me.rerere.mod

import java.io.File
import okhttp3.OkHttpClient
import kotlinx.coroutines.CancellationException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.Access

internal data class Listing(val repo:String,val spec:PluginManifest,val tag:String,val sha:String,val author:String,val changes:String) {
    val compatible get() = spec.api==PLUGIN_API && spec.permissions.all { key->Access.entries.any { it.key==key } }
    // New installs may use a cached listing; upgrades must pass the same policy as the batch.
    fun canInstallFromDetails(old:PluginRow?,updates:List<Listing>) = compatible && (old==null || this in updates)
    fun verified(data:ByteArray):ByteArray {
        require(compatible && data.digest()==sha && PluginPackage.read(data).spec==spec) { "Catalog/package mismatch" }
        return data
    }
    fun download(client:OkHttpClient=GitHubSource.client):ByteArray {
        val bytes=try { GitHubSource.download("$repo/releases/tag/$tag",client) }
            catch (_:java.io.IOException) { GitHubSource.mirrored(repo,tag,client) }
        return verified(bytes)
    }
}
internal data class CatalogResult(val listings:List<Listing>,val cached:Boolean)

/** Source writes are actions, not replacement lists made from old Compose snapshots. */
internal sealed interface MarketSourceEdit {
    val value:String
    data class Add(override val value:String):MarketSourceEdit
    data class Remove(override val value:String):MarketSourceEdit
}

/** A publication stamp allocated under the same source-file lock also orders asynchronous reads. */
internal data class MarketSourcesSnapshot(val stamp:Long=0,val values:List<String> = listOf(Marketplace.DEFAULT)) {
    fun accept(next:MarketSourcesSnapshot)=if(next.stamp>stamp) next else this
    fun canonical(value:String)=values.firstOrNull {it.equals(value,true)}
}

/** Never deliver an earlier source's catalog (or refresh generation) as the current source. */
internal data class MarketCatalogSnapshot(val repo:String,val revision:Int,val result:CatalogResult) {
    fun current(selected:String,generation:Int)=result.takeIf {repo==selected && revision==generation}
}
internal class Marketplace(private val home:File, private val fetch:(String)->ByteArray=GitHubSource::catalog) {
    private class CacheWriteOrder(var inFlight:Int=0,var issued:Long=0,var committed:Long=0)
    companion object {
        // Ordering is shared by all Marketplace instances writing the same cache file.
        // Keep entries only while that cache has outstanding fetches.
        private val cacheLock=Any()
        private val cacheWrites=mutableMapOf<File,CacheWriteOrder>()
        const val DEFAULT="AgonyTany/RikkaHub-Plugins"
        // File updates are short and bounded; a single process-wide lock also covers
        // distinct Marketplace instances opening the same market directory.
        private val sourceLock=Any()
        private var sourceStamp=0L
        fun source(value:String):String {
            val s=GitHubSource.normalize(value)
            require(s.length<=150 && '/' !in s.substringAfter('/'))
            return s
        }
        fun parse(repo:String,bytes:ByteArray):List<Listing> {
            require(bytes.size<=1048576)
            val root=Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence=true)).jsonObject
            require(root.getValue("schema").jsonPrimitive.int==1)
            val entries=root.getValue("plugins").jsonArray
            require(entries.size<=512)
            val ids=hashSetOf<String>()
            return entries.map { element ->
                val obj=element.jsonObject
                fun field(name:String)=obj.getValue(name).jsonPrimitive.content
                val manifest=obj.getValue("manifest").jsonObject
                val api=manifest.getValue("api").jsonPrimitive.int
                val spec=PluginManifest.parse(JsonObject(manifest+("api" to JsonPrimitive(PLUGIN_API))).toString()).copy(api=api)
                require(ids.add(spec.id))
                val tag=field("tag");val hash=field("sha256")
                require(tag.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")) && hash.matches(Regex("[0-9a-f]{64}")))
                Listing(source(repo),spec,tag,hash,field("author").take(100),field("changes").take(2048))
            }
        }
        fun parseSources(bytes:ByteArray):List<String> {
            require(bytes.size<=8192)
            val values=bytes.decodeToString(throwOnInvalidSequence=true).lineSequence().filter {it.isNotBlank()}.map(::source).toList()
            require(values.size<=32)
            return (listOf(DEFAULT)+values).distinctBy { it.lowercase() }
        }
    }
    private val sources=File(home,"market-sources.txt")
    private fun save(file:File,data:ByteArray) {
        home.mkdirs();val temp=File.createTempFile("catalog-",".tmp",home)
        try {
            temp.outputStream().use { it.write(data);it.fd.sync() }
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
    private fun readSources()=if(sources.isFile) parseSources(sources.inputStream().use {it.bounded(8192)}) else listOf(DEFAULT)
    private fun writeSources(values:List<String>):List<String> {
        val checked=parseSources(values.filterNot {it.equals(DEFAULT,true)}.joinToString("\n").toByteArray())
        // Store the canonical deduplicated list; the built-in source is supplied by parseSources.
        save(sources,checked.drop(1).joinToString("\n").toByteArray())
        return checked
    }
    fun sources()=synchronized(sourceLock) {readSources()}
    fun saveSources(values:List<String>):List<String> = synchronized(sourceLock) {
        writeSources(values).also {sourceStamp++}
    }
    fun sourceSnapshot():MarketSourcesSnapshot = synchronized(sourceLock) {
        val current=readSources()
        MarketSourcesSnapshot(++sourceStamp,current)
    }
    fun editSource(action:MarketSourceEdit):MarketSourcesSnapshot = synchronized(sourceLock) {
        val current=readSources()
        val value=source(action.value)
        val existing=current.firstOrNull {it.equals(value,true)}
        val updated=when(action) {
            is MarketSourceEdit.Add -> {
                require(existing==null) { "Duplicate source" }
                writeSources(current+value)
            }
            is MarketSourceEdit.Remove -> {
                require(!value.equals(DEFAULT,true)) { "Cannot remove default source" }
                if(existing==null) current else writeSources(current-existing)
            }
        }
        MarketSourcesSnapshot(++sourceStamp,updated)
    }
    fun updateList(state:LibraryState,source:String,result:CatalogResult):List<Listing> {
        if (result.cached) return emptyList()
        val local=state.rows.associateBy { it.spec.id }
        return result.listings.filter { item ->
            val row=local[item.spec.id] ?: return@filter false
            item.repo==source && row.version.origin==source && row.version.catalog && !row.version.pinned &&
                item.compatible && !PluginManifest.meets(row.spec.version,item.spec.version)
        }
    }
    fun update(row:PluginRow):Listing {
        val repo=requireNotNull(row.version.origin)
        require(row.version.catalog && !row.version.pinned && repo in sources())
        val fresh=load(repo)
        require(!fresh.cached) { "Cannot verify updates offline" }
        return fresh.listings.single { it.spec.id==row.spec.id && it.repo==repo && it.compatible }
    }
    fun load(value:String):CatalogResult {
        val repo=source(value);val f=File(home,"${repo.toByteArray().digest()}.json")
        val key=File(home.canonicalFile,f.name)
        val (order,stamp)=synchronized(cacheLock) {
            val pending=cacheWrites.getOrPut(key) {CacheWriteOrder()}
            pending.inFlight++
            pending to ++pending.issued
        }
        return try {
            val raw=fetch(repo);val result=parse(repo,raw)
            // Keep the network and parsing outside the lock. An older response may
            // still be returned to its caller, but never replace a later success.
            synchronized(cacheLock) {
                if(stamp>order.committed) {
                    save(f,raw)
                    order.committed=stamp
                }
            }
            CatalogResult(result,false)
        } catch(e:CancellationException) {
            throw e
        } catch(e:Exception) {
            if(!f.isFile) throw e
            CatalogResult(parse(repo,f.inputStream().use {it.bounded(1048576)}),true)
        } finally {
            synchronized(cacheLock) {
                if(--order.inFlight==0) cacheWrites.remove(key)
            }
        }
    }
}
