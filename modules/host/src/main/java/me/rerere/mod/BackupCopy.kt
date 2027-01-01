package me.rerere.mod

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CheckedInputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object BackupCopy {
    /** ZipFile may not check CRC; validate bounded metadata records explicitly. */
    internal fun readEntry(zip:ZipFile,entry:ZipEntry,limit:Int):ByteArray {
        require(entry.size in 0..limit.toLong() && entry.crc>=0)
        val checksum=CRC32()
        val bytes=CheckedInputStream(zip.getInputStream(entry),checksum).use { it.bounded(limit) }
        require(bytes.size.toLong()==entry.size && checksum.value==entry.crc) { "Backup entry integrity check failed" }
        return bytes
    }

    suspend fun transfer(input:InputStream,out:OutputStream,limit:Long,progress:(Long)->Unit={}):Long {
        require(limit>=0)
        val buf=ByteArray(64*1024)
        var total=0L
        while(true) {
            currentCoroutineContext().ensureActive()
            val n=input.read(buf)
            if(n<0) break
            require(n.toLong()<=limit-total) { "Not enough space or invalid entry size" }
            out.write(buf,0,n);total+=n;progress(total)
        }
        return total
    }
}
