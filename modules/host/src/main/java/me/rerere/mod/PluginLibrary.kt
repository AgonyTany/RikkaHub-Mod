package me.rerere.mod

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class Installed(val hash:String, val previous:String?=null, val enabled:Boolean=false,
    val origin:String?=null, val pinned:Boolean=false, val fault:Fault?=null, val catalog:Boolean=false) {
    init {
        // Index metadata is validated before registering any package. Invalid history
        // otherwise survives load and can fail blob cleanup after a committed mutation.
        require(hash.matches(Regex("[0-9a-f]{64}")))
        require(previous==null || previous!=hash && previous.matches(Regex("[0-9a-f]{64}")))
    }
}
internal data class PluginRow(val spec: PluginManifest, val version: Installed, val subject: Identity)
internal data class LibraryState(val rows:List<PluginRow> = emptyList(),val paused:Boolean=false,val error:Boolean=false)

/** Immutable blob store + atomically replaced index. Installation never evaluates a downloaded script. */
internal class PluginLibrary(private val root: File,private val registry:PluginRegistry,val runtime:ScriptRuntime) {
    private val index=File(root,"index.json")
    private val blobs=File(root,"packages")
    private val mutable=MutableStateFlow(LibraryState())
    val state=mutable.asStateFlow()
    private var loaded=false
    private var rows=linkedMapOf<String,PluginRow>()
    private var paused=false
    private val quarantine=mutableListOf<JsonElement>()
    init { runtime.observeTrips(::trip) }
    @Synchronized private fun trip(entry:Registration,subject:Identity,reason:Fault) {
        val row=rows[subject.id] ?: return
        if(row.subject!=subject || entry !in registry.catalog().entries) return
        registry.disable(subject.id)
        syncDisabled(subject.id)
        rows[subject.id]=row.copy(version=row.version.copy(enabled=false,fault=reason))
        try {write();announce()} catch (_:Exception) {
            // Do not reactivate a failed plugin if the index cannot be committed.
            paused=true;registry.disableAll();announce(true)
        }
    }
    private fun blob(hash:String):File {
        require(hash.matches(Regex("[0-9a-f]{64}")))
        return File(blobs,"$hash.zip")
    }
    private fun read(hash:String): BundleInfo {
        val bytes=blob(hash).inputStream().use { it.bounded(PluginPackage.MAX) }
        require(bytes.digest()==hash)
        return PluginPackage.read(bytes)
    }
    private fun atomic(file: File, bytes:ByteArray) {
        file.parentFile!!.mkdirs()
        val tmp=File.createTempFile("staging-",".tmp",file.parentFile)
        try {
            tmp.outputStream().use { it.write(bytes);it.fd.sync() }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    private fun write() {
        val data=buildJsonObject {
            put("schema",1);put("paused",paused)
            putJsonArray("items") { quarantine.forEach { add(it) }; rows.forEach { (id,row) -> addJsonObject {
                val v=row.version
                put("id",id);put("hash",v.hash);put("enabled",v.enabled);put("pinned",v.pinned);put("catalog",v.catalog)
                v.fault?.let { put("fault",it.name) }
                v.previous?.let { put("previous",it) };v.origin?.let { put("origin",it) }
            } } }
        }
        atomic(index,data.toString().toByteArray())
    }
    private fun announce(error:Boolean=false) { mutable.value=LibraryState(rows.values.toList(),paused,error || quarantine.isNotEmpty()) }
    private fun attach(info:BundleInfo,v:Installed): PluginRow {
        val identity=runtime.install(info.source,info.handlers,info.resources)
        return PluginRow(info.spec,v,identity)
    }
    private fun activate() {
        if (!paused) registry.enableAll(rows.filterValues { it.version.enabled }.keys)
    }
    @Synchronized fun emergencyPause() {
        registry.disableAll()
        paused=true
        load(true)
        paused=true
        write();announce()
    }
    @Synchronized fun disableForRecovery(id:String) = transaction {
        check(paused);syncDisabled(id)
    }
    @Synchronized fun load(forcePaused:Boolean = false) {
        if (loaded) return
        if (!index.exists()) { loaded=true;return }
        try {
            val data=Json.parseToJsonElement(index.inputStream().use { it.bounded(512*1024) }.decodeToString()).jsonObject
            require(data.getValue("schema").jsonPrimitive.int==1)
            paused=forcePaused || data.getValue("paused").jsonPrimitive.boolean
            val items=data.getValue("items").jsonArray
            require(items.size<=128)
            quarantine.clear()
            for (item in items) try {
                val obj=item.jsonObject
                fun field(key:String)=obj[key]?.jsonPrimitive?.contentOrNull
                val id=requireNotNull(field("id"))
                val v=Installed(requireNotNull(field("hash")),field("previous"),field("enabled").toBoolean(),field("origin"),field("pinned").toBoolean(),Fault.entries.find { it.name==field("fault") },field("catalog").toBoolean())
                val info=read(v.hash)
                require(id==info.spec.id && id !in rows)
                rows[id]=attach(info,v)
            } catch (_: Exception) { quarantine.add(item) }
            loaded=true
            try { activate();announce() } catch (_: Exception) { paused=true;announce(true) }
        } catch (e:Exception) {
            rows.keys.toList().forEach { registry.uninstall(it) };rows.clear();paused=true;announce(true);throw e
        }
    }
    private fun transaction(action:()->Unit) {
        load()
        val old=LinkedHashMap(rows);val oldPaused=paused; val broken=quarantine.toList()
        try { action();write();announce() }
        catch (e:Exception) {
            registry.disableAll()
            (rows.keys+old.keys).distinct().forEach { id -> if(registry.catalog().plugins.any { it.manifest.id==id }) registry.uninstall(id) }
            rows.clear();paused=oldPaused;quarantine.clear();quarantine.addAll(broken)
            for ((id,row) in old) rows[id]=attach(read(row.version.hash),row.version)
            activate();announce();throw e
        }
        val keep=rows.values.flatMap { listOfNotNull(it.version.hash,it.version.previous) }.toSet()
        old.values.flatMap { listOfNotNull(it.version.hash,it.version.previous) }.distinct().filterNot { it in keep }.forEach { blob(it).delete() }
    }
    @Synchronized fun install(payload: ByteArray, source:String?=null, updateOf:String?=null, catalog:Boolean=false) {
        load()
        val bytes=payload.copyOf();val info=PluginPackage.read(bytes);val id=info.spec.id
        val old=rows[id]
        val repair=quarantine.firstOrNull { (it as? JsonObject)?.get("id")==JsonPrimitive(id) }
        require(if (old==null) updateOf==null && (repair!=null || rows.size+quarantine.size<128) else updateOf==id)
        val origin=source?.let(GitHubSource::normalize)?.substringBefore("/releases/")
        if(catalog) require(origin!=null && Marketplace.source(origin)==origin)
        if (old!=null) {
            require(!old.version.catalog || catalog)
            require(!old.version.pinned && old.version.origin==origin)
            require(!PluginManifest.meets(old.spec.version,info.spec.version))
        }
        val hash=bytes.digest()
        atomic(blob(hash),bytes)
        try { transaction {
            if (old!=null) { registry.uninstall(id);syncDisabled(id) }
            rows[id]=attach(info,Installed(hash,old?.version?.hash,origin=origin,catalog=catalog))
            if(repair!=null) quarantine.remove(repair)
        } } catch(e:Exception) { if(rows.values.none { it.version.hash==hash || it.version.previous==hash }) blob(hash).delete();throw e }
    }
    private fun syncDisabled(id:String) {
        val off=mutableSetOf(id)
        do {
            val length=off.size
            rows.values.filter { it.spec.dependencies.keys.any(off::contains) }.forEach { off.add(it.spec.id) }
        } while (length!=off.size)
        off.forEach { key -> rows[key]?.let { rows[key]=it.copy(version=it.version.copy(enabled=false)) } }
    }
    @Synchronized fun toggle(id:String,on:Boolean) = transaction {
        check(!paused)
        val row=rows.getValue(id)
        if(on) { registry.enable(id);rows[id]=row.copy(version=row.version.copy(enabled=true,fault=null)) }
        else {registry.disable(id);syncDisabled(id)}
    }
    @Synchronized fun pause(value:Boolean) = transaction {
        paused=value
        if(value) registry.disableAll() else activate()
    }
    @Synchronized fun pin(id:String,value:Boolean) = transaction {
        val row=rows.getValue(id); rows[id]=row.copy(version=row.version.copy(pinned=value))
    }
    @Synchronized fun rollback(id:String) = transaction {
        val row=rows.getValue(id);val v=row.version;val previous=requireNotNull(v.previous)
        val info=read(previous);require(info.spec.id==id)
        registry.uninstall(id);syncDisabled(id)
        rows[id]=attach(info,v.copy(hash=previous,previous=v.hash,enabled=false,fault=null))
    }
    @Synchronized fun remove(id:String) = transaction {
        registry.uninstall(id);syncDisabled(id);rows.remove(id)
    }
    @Synchronized fun move(id:String,offset:Int) = transaction {
        val list=rows.values.toMutableList();val from=list.indexOfFirst { it.spec.id==id };require(from>=0)
        val dest=(from+offset).coerceIn(0,list.lastIndex);list.add(dest,list.removeAt(from));rows=list.associateByTo(linkedMapOf()){it.spec.id}
    }
    @Synchronized fun assets(actor:Identity):Map<String,String> {
        val row=rows.getValue(actor.id)
        check(row.subject==actor && row.version.enabled && !paused)
        return read(row.version.hash).resources
    }
    @Synchronized fun icon(id:String)=read(rows.getValue(id).version.hash).icon
}

internal object Libraries {
    @Volatile private var library: PluginLibrary?=null
    fun assets(actor:Identity) = checkNotNull(library).assets(actor)
    @Synchronized fun get(context:Context): PluginLibrary = library ?: PluginLibrary(
        File(context.applicationContext.filesDir,"plugins"),PluginHost.registry,PluginHost.scripts(context)
    ).also { if(Recovery.blocked(context)) it.emergencyPause();library=it }
}
