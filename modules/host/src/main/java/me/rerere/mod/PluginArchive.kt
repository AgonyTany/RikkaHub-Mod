package me.rerere.mod

import java.io.File
import java.nio.file.Files
import java.util.zip.*
import kotlinx.serialization.json.*

/** Only declared, digest-verified, non-executable-at-import plugin bundles. Never restore grants from an ordinary ZIP. */
object PluginArchive {
    private const val INDEX="plugins/index.json"
    private const val LIMIT=512*1024
    private fun emptyIndex()="""{"schema":1,"paused":true,"items":[]}""".toByteArray()
    private data class IndexPlan(val root:JsonObject,val required:Map<String,String>,val optional:Map<String,String>)
    private fun index(bytes:ByteArray):IndexPlan {
        val root=Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence=true)).jsonObject
        require(root.getValue("schema").jsonPrimitive.int==1)
        root.getValue("paused").jsonPrimitive.boolean
        val items=root.getValue("items").jsonArray
        require(items.size<=128)
        val files=linkedMapOf<String,String>();val ids=mutableSetOf<String>()
        for (entry in items.filterNot { it.isQuarantinedRecord() }) {
            val row=entry.jsonObject
            val id=requireNotNull(row.declaredPluginId())
            require(ids.add(id))
            row["origin"]?.jsonPrimitive?.contentOrNull?.let { GitHubSource.normalize(it) }
            for (key in listOf("hash","previous")) {
                if(key=="previous" && key !in row) continue
                val hash=row.getValue(key).jsonPrimitive.content
                require(hash.matches(Regex("[0-9a-f]{64}")))
                require(files.put("plugins/packages/$hash.zip",id)==null)
            }
        }
        // Explicitly quarantined records are inert metadata. Preserve verified
        // historical bundles when still available, but a missing or damaged
        // quarantine blob must not prevent a normal backup of accepted data.
        val optional=linkedMapOf<String,String>()
        for (entry in items.filter { it.isQuarantinedRecord() }) {
            val id=entry.declaredPluginId() ?: continue
            for(hash in entry.declaredPackageHashes()) {
                val name="plugins/packages/$hash.zip"
                if(name !in files) optional.putIfAbsent(name,id)
            }
        }
        return IndexPlan(root,files,optional)
    }
    private fun validate(name:String,owner:String,bytes:ByteArray) {
        require(name=="plugins/packages/${bytes.digest()}.zip") { "Corrupted plugin archive" }
        require(PluginPackage.read(bytes).spec.id==owner) { "Plugin identity mismatch" }
    }
    fun export(files:File,out:ZipOutputStream,complete:Boolean=false) {
        val file=File(files,INDEX)
        val sources=File(files,"mod-market/market-sources.txt")
        if(sources.isFile && sources.canonicalFile==File(files.canonicalFile,"mod-market/market-sources.txt")) {
            val data=sources.inputStream().use { it.bounded(8192) }
            Marketplace.parseSources(data)
            out.putNextEntry(ZipEntry("mod-market/market-sources.txt"));out.write(data);out.closeEntry()
        }
        if(Files.notExists(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if(complete) {
                out.putNextEntry(ZipEntry(INDEX));out.write(emptyIndex());out.closeEntry()
            }
            return
        }
        fun read(name:String,max:Int):ByteArray {
            val source=File(files,name)
            require(source.canonicalPath==File(files.canonicalFile,name).absolutePath && source.isFile)
            return source.inputStream().use { it.bounded(max) }
        }
        fun put(name:String,data:ByteArray) {
            out.putNextEntry(ZipEntry(name));out.write(data);out.closeEntry()
        }
        val data=read(INDEX,LIMIT)
        val plan=index(data)
        put(INDEX,data)
        for ((name,id) in plan.required) {
            val bytes=read(name,PluginPackage.MAX);validate(name,id,bytes);put(name,bytes)
        }
        for ((name,id) in plan.optional) {
            // Ordinary ZIP keeps only bytes that pass the same integrity and
            // identity checks as accepted packages; the original row is retained.
            val bytes=try { read(name,PluginPackage.MAX).also { validate(name,id,it) } }
                catch (_:Exception) { continue }
            put(name,bytes)
        }
    }
    fun stage(zip:ZipFile,stagingFiles:File,complete:Boolean=false):Int {
        val sources="mod-market/market-sources.txt"
        val matches=zip.entries().asSequence().filter { it.name==sources }.take(2).toList()
        if(matches.isNotEmpty()) {
            val data=BackupCopy.readEntry(zip,matches.single(),8192)
            Marketplace.parseSources(data)
            val file=File(stagingFiles,sources)
            check(file.parentFile!!.mkdirs() && file.createNewFile());file.writeBytes(data)
        }
        val entries=mutableMapOf<String,ZipEntry>()
        for (entry in zip.entries()) {
            if(!entry.name.startsWith("plugins/") || entry.isDirectory) continue
            require(entries.size<257 && entries.put(entry.name,entry)==null)
        }
        if(entries.isEmpty() && !complete) return matches.size
        require(!File(stagingFiles,"plugins").exists())
        fun stageFile(name:String,data:ByteArray) {
            val file=File(stagingFiles,name)
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            require(!Files.isSymbolicLink(file.toPath()) && file.createNewFile())
            file.outputStream().use { it.write(data);it.fd.sync() }
        }
        // A complete archive represents an explicit whole-tree replacement, even
        // when an older complete archive omitted an empty source library. An
        // ordinary legacy archive without plugin data still leaves it untouched.
        if(entries.isEmpty()) {
            stageFile(INDEX,emptyIndex());return matches.size+1
        }
        val plan=index(BackupCopy.readEntry(zip,entries.getValue(INDEX),LIMIT))
        require(entries.keys.containsAll(plan.required.keys+INDEX) &&
            entries.keys.all { it==INDEX || it in plan.required || it in plan.optional })
        for ((name,id) in (plan.required+plan.optional.filterKeys(entries::containsKey))) {
            val bytes=BackupCopy.readEntry(zip,entries.getValue(name),PluginPackage.MAX)
            validate(name,id,bytes);stageFile(name,bytes)
        }
        // Keep the previous per-plugin toggle choices but suspend automatic activation until review.
        val safe=JsonObject(plan.root+ ("paused" to JsonPrimitive(true)))
        stageFile(INDEX,safe.toString().toByteArray())
        return entries.size+matches.size
    }
}
