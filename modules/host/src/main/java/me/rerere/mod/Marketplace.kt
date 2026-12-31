package me.rerere.mod

import java.io.File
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
    fun download():ByteArray {
        val bytes=try { GitHubSource.download("$repo/releases/tag/$tag") }
            catch (_:java.io.IOException) { GitHubSource.mirrored(repo,tag) }
        return verified(bytes)
    }
}
internal data class CatalogResult(val listings:List<Listing>,val cached:Boolean)
internal class Marketplace(private val home:File, private val fetch:(String)->ByteArray=GitHubSource::catalog) {
    companion object {
        const val DEFAULT="AgonyTany/RikkaHub-Plugins"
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
    fun sources()=if(sources.isFile) parseSources(sources.inputStream().use { it.bounded(8192) }) else listOf(DEFAULT)
    fun saveSources(values:List<String>):List<String> {
        val bytes=values.filterNot {it==DEFAULT}.joinToString("\n").toByteArray()
        val checked=parseSources(bytes);save(sources,bytes);return checked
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
        return try {
            val raw=fetch(repo);val result=parse(repo,raw);save(f,raw);CatalogResult(result,false)
        } catch(e:Exception) {
            if(!f.isFile) throw e
            CatalogResult(parse(repo,f.inputStream().use {it.bounded(1048576)}),true)
        }
    }
}
