package me.rerere.mod

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object BackupCopy {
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
