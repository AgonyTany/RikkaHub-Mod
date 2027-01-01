package me.rerere.mod

import org.junit.Assert.*
import org.junit.Test

class CrashReportTest {
    @Test fun deepestFirstWithAllFrames() {
        val inner=IllegalStateException("synthetic inner body marker")
        val error=RuntimeException("synthetic outer body marker",inner)
        error.stackTrace=Array(850){ StackTraceElement("sample.Module","item$it","Test.kt",it+1) }
        val report=CrashReport.render("main",error)
        assertTrue(report.startsWith("Root cause: java.lang.IllegalStateException\n"))
        assertFalse(report.contains("synthetic inner body marker"))
        assertFalse(report.contains("synthetic outer body marker"))
        assertTrue(report.length>8000);assertTrue(report.contains("item849"));assertTrue(report.contains("Caused by:"))
    }
    @Test fun redactSensitiveFields() {
        val data="Authorization: Bearer fake-token\npassword=hunter\napi_key=example\n-----BEGIN OPENSSH PRIVATE KEY-----\nhiddenkey\n-----END OPENSSH PRIVATE KEY-----\nordinary external body"
        val error=IllegalStateException(data)
        error.stackTrace=arrayOf(StackTraceElement("sample.Module","work","Test.kt",41))
        val result=CrashReport.render("main",error)
        listOf("fake-token","hunter","example","hiddenkey","ordinary external body").forEach { assertFalse(result.contains(it)) }
        assertTrue(result.contains("sample.Module.work(Test.kt:41)"))
    }

    @Test fun nestedAndSuppressedExceptionsKeepTypesAndFramesNotExternalMessagesOrThread() {
        val inner=IllegalArgumentException("synthetic response body")
        inner.stackTrace=arrayOf(StackTraceElement("sample.Parser","parse","Parser.kt",27))
        val outer=IllegalStateException("synthetic prompt",inner)
        outer.stackTrace=arrayOf(StackTraceElement("sample.Host","call","Host.kt",18))
        val suppressed=java.io.IOException("synthetic diagnostic text from remote source")
        suppressed.stackTrace=arrayOf(StackTraceElement("sample.IO","close","IO.kt",9))
        outer.addSuppressed(suppressed)
        val report=CrashReport.render("synthetic user-supplied thread label",outer)
        listOf("synthetic response body","synthetic prompt","synthetic diagnostic text","synthetic user-supplied").forEach { assertFalse(report.contains(it)) }
        assertTrue(report.startsWith("Root cause: java.lang.IllegalArgumentException\n"))
        assertTrue(report.contains("Thread: [background]"))
        assertTrue(report.contains("sample.Parser.parse(Parser.kt:27)"))
        assertTrue(report.contains("sample.Host.call(Host.kt:18)"))
        assertTrue(report.contains("Suppressed: java.io.IOException"))
        assertTrue(report.contains("sample.IO.close(IO.kt:9)"))
    }
}
