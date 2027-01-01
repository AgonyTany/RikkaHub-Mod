package me.rerere.mod

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.*

/** One archive-format boundary for local, recovery and remote backup imports. */
object ArchiveImport {
    enum class Format { ORIGINAL, SSH, FULL }
    private const val WORKSPACE_FORMAT="local-v1/format"
    private const val DATABASE="rikka_hub.db"
    private const val WAL="rikka_hub-wal"
    private const val TEMP_PREFIX="rikka-full-restore-"
    private val TEMP_NAME=Regex("rikka-full-restore-[A-Za-z0-9_-]{1,48}")
    private val LEGACY_TEMP=Regex("restore-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]zip")

    fun inspect(file:File):Format = ZipFile(file).use { z ->
        if (z.getEntry(FullBackup.ENTRY)!=null) {
            require(z.size()==1)
            Format.FULL
        } else {
            require(z.entries().asSequence().none { it.name.startsWith("local-v1/") || it.name.startsWith("full/") }) { "Expected encrypted full archive" }
            if(z.getEntry(SshSnapshot.ENTRY)!=null) Format.SSH else Format.ORIGINAL
        }
    }

    /** Run before staging even for S3/WebDAV, which do not use the local picker. */
    fun validateForRestore(zip:ZipFile,full:Boolean,includeDatabase:Boolean,portable:Boolean) {
        val special=linkedMapOf<String,java.util.zip.ZipEntry>()
        val requiredNames=setOf(DATABASE,WAL,"settings.json",SshSnapshot.ENTRY,WORKSPACE_FORMAT)
        for(entry in zip.entries()) {
            val name=entry.name
            require(!name.startsWith("full/")) { "Expected unpacked backup archive" }
            require(full || !name.startsWith("local-v1/")) { "Expected encrypted full archive" }
            if(name in requiredNames) require(special.put(name,entry)==null) { "Duplicate backup entry" }
        }
        fun one(name:String)=special[name]
        val database=one(DATABASE)
        val wal=one(WAL)
        val settings=one("settings.json")
        if(full) {
            require(includeDatabase && portable)
            require(database!=null && !database.isDirectory && database.size>0 && settings!=null && !settings.isDirectory)
            val marker=requireNotNull(one(WORKSPACE_FORMAT))
            require(BackupCopy.readEntry(zip,marker,1).contentEquals(byteArrayOf(1)))
        }
        one(SshSnapshot.ENTRY)?.let { envelope ->
            require(database!=null && !database.isDirectory && database.size>0 && wal==null) { "Portable SSH requires its matching standalone database" }
            require(!envelope.isDirectory && envelope.size in 44..(4*1024*1024+44L))
            BackupCopy.readEntry(zip,envelope,4*1024*1024+44)
            if(includeDatabase) require(portable) { "Portable SSH requires its backup password" }
        }
    }

    private fun discardQuietly(file:File) {
        try { WorkspaceArchive.discard(file) }
        catch (_:IOException) { /* startup can retry stale private data */ }
        catch (_:SecurityException) { /* do not block startup after a completed transaction */ }
    }

    /** At app startup only, before any new import begins. Preserve unrelated cache entries. */
    fun cleanupAbandoned(cache:File) {
        cache.listFiles()?.filter { TEMP_NAME.matches(it.name) || LEGACY_TEMP.matches(it.name) }
            ?.forEach(::discardQuietly)
    }

    suspend fun stage(file:File, cache:File, format:Format, password:CharArray?,
                      progress:(Long)->Unit={}, apply:suspend (File,Boolean)->Unit) {
        require(withContext(Dispatchers.IO) { inspect(file) }==format)
        if(format!=Format.FULL) {
            withContext(Dispatchers.IO) {
                ZipFile(file).use { validateForRestore(it,false,format==Format.SSH,password!=null) }
            }
            apply(file,false);return
        }
        val directory=withContext(Dispatchers.IO) { Files.createTempDirectory(cache.toPath(),TEMP_PREFIX).toFile() }
        val output=File(directory,"archive.zip")
        try {
            withContext(Dispatchers.IO) {
                FullBackup.read(file,output,checkNotNull(password)) { n -> ensureActive();progress(n) }
                ZipFile(output).use { inner ->
                    validateForRestore(inner,true,true,true)
                    var free=cache.usableSpace-32L*1024*1024
                    for(e in inner.entries()) {
                        ensureActive(); require(e.size>=0 && e.size<=free) { "Insufficient space for restore" }
                        free-=e.size
                    }
                }
            }
            apply(output,true)
        } finally { discardQuietly(directory) }
    }
}
