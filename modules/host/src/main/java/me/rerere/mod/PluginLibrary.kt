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
internal data class LibraryState(val rows:List<PluginRow> = emptyList(),val paused:Boolean=false,val error:Boolean=false,
    val activeToolOwners:Set<String> = emptySet())

// Keep unrecognized records as evidence rather than treating them as installable rows.
internal fun JsonElement.isQuarantinedRecord() =
    (this as? JsonObject)?.get("quarantined")==JsonPrimitive(true)
internal fun JsonElement.quarantinedRecord():JsonObject =
    if(this is JsonObject) JsonObject(this+("quarantined" to JsonPrimitive(true)))
    else buildJsonObject { put("quarantined",true);put("record",this@quarantinedRecord) }
internal fun JsonElement.declaredPluginId():String? {
    val id=(this as? JsonObject)?.get("id") as? JsonPrimitive ?: return null
    return id.content.takeIf { id.isString && it.length in 1..96 && it.matches(Regex("[a-z][a-z0-9_-]*(?:[.][a-z0-9_-]+)*")) }
}
internal fun JsonElement.declaredPackageHashes():List<String> {
    val obj=this as? JsonObject ?: return emptyList()
    return listOf("hash","previous").mapNotNull { key ->
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[0-9a-f]{64}")) }?.content
    }
}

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
            putJsonArray("items") { rows.forEach { (id,row) -> addJsonObject {
                val v=row.version
                put("id",id);put("hash",v.hash);put("enabled",v.enabled);put("pinned",v.pinned);put("catalog",v.catalog)
                v.fault?.let { put("fault",it.name) }
                v.previous?.let { put("previous",it) };v.origin?.let { put("origin",it) }
            } }; quarantine.forEach { add(it.quarantinedRecord()) } }
        }
        atomic(index,data.toString().toByteArray())
    }
    private fun announce(error:Boolean=false) {
        val owners=registry.catalog().chatTools().mapTo(linkedSetOf()) { it.owner }
        mutable.value=LibraryState(rows.values.toList(),paused,error || quarantine.isNotEmpty() || !runtime.permissions.isHealthy(),owners)
    }
    private fun attach(info:BundleInfo,v:Installed): PluginRow {
        val hash=v.hash
        val identity=runtime.installStored(ScriptSource(info.source,info.handlers,info.resources)) {
            // Capture the immutable on-disk package reference, not the parsed BundleInfo.
            val current=read(hash)
            ScriptSource(current.source,current.handlers,current.resources)
        }
        return PluginRow(info.spec,v,identity)
    }
    private fun activate() {
        if (!paused) { check(runtime.permissions.isHealthy()); registry.enableAll(rows.filterValues { it.version.enabled }.keys) }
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
        if (!index.exists()) { loaded=true;paused=forcePaused || !runtime.permissions.isHealthy();announce();return }
        try {
            val data=Json.parseToJsonElement(index.inputStream().use { it.bounded(512*1024) }.decodeToString()).jsonObject
            require(data.getValue("schema").jsonPrimitive.int==1)
            paused=forcePaused || data.getValue("paused").jsonPrimitive.boolean || !runtime.permissions.isHealthy()
            val items=data.getValue("items").jsonArray
            require(items.size<=128)
            quarantine.clear()
            // Count all declared unmarked identities before loading any package; a
            // missing or damaged archive must not remove a recorded ambiguity.
            val ambiguous=items.asSequence().filterNot { it.isQuarantinedRecord() }
                .mapNotNull { it.declaredPluginId() }.groupingBy { it }.eachCount()
                .filterValues { it>1 }.keys
            var normalized=false
            for (item in items) try {
                val obj=item.jsonObject
                if(obj.isQuarantinedRecord()) { quarantine.add(item);continue }
                fun field(key:String)=obj[key]?.jsonPrimitive?.contentOrNull
                val id=requireNotNull(obj.declaredPluginId())
                val v=Installed(requireNotNull(field("hash")),field("previous"),field("enabled").toBoolean(),field("origin"),field("pinned").toBoolean(),Fault.entries.find { it.name==field("fault") },field("catalog").toBoolean())
                val info=read(v.hash)
                require(id==info.spec.id)
                if(id in rows) { quarantine.add(item);normalized=true;continue }
                rows[id]=attach(info,v)
            } catch (_: Exception) { quarantine.add(item);normalized=true }
            // A legacy unmarked duplicate cannot prove which version was intentionally enabled.
            // Preserve the accepted row, but require explicit reenable for ambiguous IDs.
            ambiguous.forEach(::syncDisabled)
            // Commit normalized quarantine metadata before activation so ordinary
            // export can preserve it without needing damaged/missing blobs. On an
            // unavailable index, keep all records in memory and fail paused.
            if(normalized || ambiguous.isNotEmpty()) {
                try { write() } catch (_:Exception) { paused=true }
            }
            loaded=true
            try { activate();announce() } catch (_: Exception) { paused=true;announce(true) }
        } catch (e:Exception) {
            rows.keys.toList().forEach { registry.uninstall(it) };rows.clear();paused=true;announce(true);throw e
        }
    }
    private fun activeIds()=registry.catalog().plugins.filter { it.state==PluginState.ACTIVE }.mapTo(linkedSetOf()) { it.manifest.id }
    private fun transaction(action:()->Unit) {
        load()
        val old=LinkedHashMap(rows);val oldPaused=paused;val broken=quarantine.toList();val oldActive=activeIds()
        try { action();write();announce() }
        catch (e:Exception) {
            try {
                // Failed validation or an index write must not tear down unrelated registrations.
                // Replace only installed definitions that changed or disappeared, then restore the
                // former active set. Already-active unchanged sessions retain their generation.
                val actual=registry.catalog().plugins.associateBy { it.manifest.id }
                val changed=(actual.keys+old.keys).filter { id ->
                    val before=old[id];before==null || actual[id]?.manifest!=before.spec ||
                        rows[id]?.version?.hash!=before.version.hash
                }
                changed.filter { it in actual }.forEach(registry::uninstall)
                val restored=LinkedHashMap(old)
                for (id in changed) old[id]?.let { restored[id]=attach(read(it.version.hash),it.version) }
                rows=restored;paused=oldPaused;quarantine.clear();quarantine.addAll(broken)
                (activeIds()-oldActive).forEach(registry::disable)
                if(activeIds()!=oldActive) registry.enableAll(oldActive)
                announce()
            } catch (rollback:Exception) {
                e.addSuppressed(rollback)
                // A real recovery failure is different from an ordinary rejected mutation.
                // Fail closed rather than expose a partially restored registration table.
                paused=true
                runCatching { registry.disableAll() }.exceptionOrNull()?.let(e::addSuppressed)
                announce(true)
            }
            throw e
        }
        val keep=(rows.values.flatMap { listOfNotNull(it.version.hash,it.version.previous) }+quarantine.flatMap { it.declaredPackageHashes() }).toSet()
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
        } } catch(e:Exception) { if(rows.values.none { it.version.hash==hash || it.version.previous==hash } && quarantine.none { hash in it.declaredPackageHashes() }) blob(hash).delete();throw e }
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
        check(!paused && runtime.permissions.isHealthy())
        val row=rows.getValue(id)
        if(on) { registry.enable(id);rows[id]=row.copy(version=row.version.copy(enabled=true,fault=null)) }
        else {registry.disable(id);syncDisabled(id)}
    }
    @Synchronized fun pause(value:Boolean) = transaction {
        check(value || runtime.permissions.isHealthy())
        paused=value
        if(value) registry.disableAll() else activate()
    }
    private fun requireEditSubject(subject:Identity?) {
        if(subject!=null && rows[subject.id]?.subject!=subject) throw PermissionEditConflict()
    }
    @Synchronized fun beginPermissionEdit(subject:Identity?):PermissionEdit {
        load()
        requireEditSubject(subject)
        return runtime.permissions.beginEdit(subject)
    }
    @Synchronized fun savePermissionEdit(edit:PermissionEdit,rule:Rule) {
        load()
        // Same monitor as install/update/remove/rollback; the draft must not
        // retarget a new package or accidentally become the global editor.
        requireEditSubject(edit.subject)
        runtime.permissions.applyEdit(edit,rule)
    }
    @Synchronized fun recoverPermissions() {
        load()
        check(paused && !runtime.permissions.isHealthy())
        // Commit the paused index before replacing unavailable policy data.
        write();runtime.permissions.recover();announce()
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
    private val instance=MutableStateFlow<PluginLibrary?>(null)
    val current=instance.asStateFlow()
    fun assets(actor:Identity) = checkNotNull(library).assets(actor)
    @Synchronized fun get(context:Context): PluginLibrary = library ?: PluginLibrary(
        File(context.applicationContext.filesDir,"plugins"),PluginHost.registry,PluginHost.scripts(context)
    ).also { if(Recovery.blocked(context)) it.emergencyPause();library=it;instance.value=it }
}
