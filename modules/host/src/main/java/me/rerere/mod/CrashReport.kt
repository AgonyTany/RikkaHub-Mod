package me.rerere.mod

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.IdentityHashMap

/** Local only. Include all stack frames, but never serialize application state or headers. */
object CrashReport {
    private val pem=Regex("-----BEGIN [^-\\r\\n]*PRIVATE KEY-----[\\s\\S]*?(?:-----END [^-\\r\\n]*PRIVATE KEY-----|$)")
    private val secret=Regex("""(?i)(authorization|cookie|password|passphrase|api[-_]?key|(?:access|refresh|id)[_-]?token|secret|private[-_]?key|token)["']?\s*[:=]\s*[^\r\n]*""")
    private val token=Regex("""(?i)\b(?:Bearer\s+\S+|(?:sk-|ghp_|github_pat_)[a-z0-9_.-]+|eyJ[\w-]+\.[\w-]+\.[\w-]+)""")
    private val link=Regex("""(?i)(https?://)[^\s/]+@|[?&](?:key|signature|code|sig)=[^\s&#]+""")
    fun clean(text:String):String {
        val a=secret.replace(pem.replace(text,"[private key removed]")) { it.groupValues[1]+"=[redacted]" }
        return link.replace(token.replace(a,"[redacted]"),"[redacted]")
    }
    fun render(thread:String,error:Throwable):String {
        val seen=IdentityHashMap<Throwable,Boolean>()
        var root=error
        while(seen.put(root,true)==null) { val next=root.cause ?: break;root=next }
        return clean("Root cause: ${root.javaClass.name}: ${root.message.orEmpty().lineSequence().first().take(512)}\nThread: $thread\n\n"+error.stackTraceToString())
    }
    private fun file(context:Context)=AtomicFile(File(context.noBackupFilesDir,"mod-last-crash.txt"))
    fun persist(context:Context,thread:String,error:Throwable):String {
        val text=render(thread,error)
        val atomic=file(context)
        val out=atomic.startWrite()
        try { out.write(text.toByteArray());atomic.finishWrite(out) }
        catch(t:Throwable) {atomic.failWrite(out);throw t}
        return text.take(8000)
    }
    fun export(context:Context,uri:android.net.Uri,preview:String) {
        val input=runCatching {
            val source=file(context).openRead().buffered()
            val expected=preview.toByteArray()
            source.mark(expected.size+1)
            val actual=ByteArray(expected.size)
            try {
                java.io.DataInputStream(source).readFully(actual)
                check(actual.contentEquals(expected));source.reset();source
            } catch(e:Exception) {source.close();throw e}
        }.getOrNull()
        (input ?: clean(preview).byteInputStream()).use { src ->
            requireNotNull(context.contentResolver.openOutputStream(uri)).use { dst -> src.copyTo(dst) }
        }
    }
}
