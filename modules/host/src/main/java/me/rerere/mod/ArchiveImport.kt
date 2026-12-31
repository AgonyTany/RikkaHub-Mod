package me.rerere.mod

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*

/** Local and recovery-mode imports must both reject an unwrapped full archive. */
object ArchiveImport {
    enum class Format { ORIGINAL, SSH, FULL }
    fun inspect(file:File):Format = ZipFile(file).use { z ->
        if (z.getEntry(FullBackup.ENTRY)!=null) {
            require(z.size()==1)
            Format.FULL
        } else {
            require(z.getEntry("local-v1/format")==null) { "Expected encrypted full archive" }
            if(z.getEntry(SshSnapshot.ENTRY)!=null) Format.SSH else Format.ORIGINAL
        }
    }
    suspend fun stage(file:File, cache:File, format:Format, password:CharArray?,
                      progress:(Long)->Unit={}, apply:suspend (File,Boolean)->Unit) {
        if(format!=Format.FULL) {apply(file,false);return}
        val output=File(cache,"restore-${java.util.UUID.randomUUID()}.zip")
        try {
            withContext(Dispatchers.IO) {
                FullBackup.read(file,output,checkNotNull(password)) { n -> ensureActive();progress(n) }
                ZipFile(output).use { inner ->
                    require(inner.getEntry("local-v1/format")!=null && inner.getEntry("settings.json")!=null)
                    var free=cache.usableSpace-32L*1024*1024
                    for(e in inner.entries()) {
                        ensureActive(); require(e.size>=0 && e.size<=free) { "Insufficient space for restore" }
                        free-=e.size
                    }
                }
            }
            apply(output,true)
        } finally {output.delete()}
    }
}
