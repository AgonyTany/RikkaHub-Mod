package me.rerere.mod

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.IdentityHashMap

/** Local diagnostics: structure and stack locations only, never external exception text. */
object CrashReport {
    private const val UNAVAILABLE="Diagnostic details unavailable (older or incomplete report omitted for privacy)."
    private val symbol=Regex("[A-Za-z0-9_.$<>-]{1,300}")
    private val knownThread=Regex("main|DefaultDispatcher-worker-[0-9]+|Thread-[0-9]+|pool-[0-9]+-thread-[0-9]+|Binder:[0-9]+_[0-9]+|FinalizerDaemon|ReferenceQueueDaemon|FinalizerWatchdogDaemon")
    private fun safeSymbol(value:String?)=value?.takeIf(symbol::matches) ?: "[unknown]"
    private fun type(error:Throwable)=safeSymbol(error.javaClass.name)
    private fun location(frame:StackTraceElement):String {
        val source=when {
            frame.isNativeMethod -> "Native Method"
            frame.fileName==null -> "Unknown Source"
            frame.lineNumber>=0 -> "${safeSymbol(frame.fileName)}:${frame.lineNumber}"
            else -> safeSymbol(frame.fileName)
        }
        return "${safeSymbol(frame.className)}.${safeSymbol(frame.methodName)}($source)"
    }
    fun render(thread:String,error:Throwable):String {
        val visited=IdentityHashMap<Throwable,Boolean>()
        var root=error
        while(visited.put(root,true)==null) { val next=root.cause ?: break; if(visited.containsKey(next)) break;root=next }
        val shown=IdentityHashMap<Throwable,Boolean>()
        return buildString {
            appendLine("Root cause: ${type(root)}")
            appendLine("Diagnostic format: 2 (exception messages omitted)")
            appendLine("Thread: ${thread.takeIf(knownThread::matches) ?: "[background]"}")
            appendLine()
            // Throwable.toString()/stackTraceToString() contain uncontrolled exception
            // messages, including nested provider response bodies, so reconstruct
            // the diagnostic stack from its structured frames instead.
            fun show(value:Throwable,prefix:String,indent:String) {
                if(shown.put(value,true)!=null) { appendLine("$indent$prefix[repeated exception]");return }
                appendLine("$indent$prefix${type(value)}")
                value.stackTrace.forEach { appendLine("$indent    at ${location(it)}") }
                value.suppressed.forEach { show(it,"Suppressed: ","$indent    ") }
                value.cause?.let { show(it,"Caused by: ",indent) }
            }
            show(error,"","")
        }
    }
    // New file identity prevents older raw-text reports from being redisplayed/exported.
    private fun file(context:Context)=AtomicFile(File(context.noBackupFilesDir,"mod-last-crash-v2.txt"))
    fun persist(context:Context,thread:String,error:Throwable):String {
        val text=render(thread,error)
        val atomic=file(context)
        val out=atomic.startWrite()
        try { out.write(text.toByteArray());atomic.finishWrite(out) }
        catch(t:Throwable) {atomic.failWrite(out);throw t}
        return text.take(8000)
    }
    private fun matchingReport(context:Context,preview:String):java.io.BufferedInputStream? {
        if(preview.isEmpty() || preview.length>8000 || !preview.startsWith("Root cause: ")) return null
        return runCatching {
            val source=file(context).openRead().buffered()
            val expected=preview.toByteArray()
            source.mark(expected.size+1)
            val actual=ByteArray(expected.size)
            try {
                java.io.DataInputStream(source).readFully(actual)
                check(actual.contentEquals(expected));source.reset();source
            } catch(e:Exception) {source.close();throw e}
        }.getOrNull()
    }
    fun safePreview(context:Context,stored:String?):String? {
        if(stored==null) return null
        return matchingReport(context,stored)?.use { stored } ?: UNAVAILABLE
    }
    fun export(context:Context,uri:android.net.Uri,preview:String) {
        val input=matchingReport(context,preview)
        (input ?: UNAVAILABLE.byteInputStream()).use { src ->
            requireNotNull(context.contentResolver.openOutputStream(uri)).use { dst -> src.copyTo(dst) }
        }
    }
}
