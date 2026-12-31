package me.rerere.mod

import org.junit.Assert.*
import org.junit.Test

class CrashReportTest {
    @Test fun deepestFirstWithAllFrames() {
        val inner=IllegalStateException("deepest")
        val error=RuntimeException("surface",inner)
        error.stackTrace=Array(850){ StackTraceElement("sample.Module","item$it","Test.kt",it+1) }
        val report=CrashReport.render("main",error)
        assertTrue(report.startsWith("Root cause: java.lang.IllegalStateException: deepest"))
        assertTrue(report.length>8000);assertTrue(report.contains("item849"));assertTrue(report.contains("Caused by:"))
    }
    @Test fun redactSensitiveFields() {
        val data="Authorization: Bearer fake-token\npassword=hunter\napi_key=example\n-----BEGIN OPENSSH PRIVATE KEY-----\nhiddenkey\n-----END OPENSSH PRIVATE KEY-----\ntrace.kt:41"
        val result=CrashReport.clean(data)
        listOf("fake-token","hunter","example","hiddenkey").forEach { assertFalse(result.contains(it)) }
        assertTrue(result.contains("trace.kt:41"))
    }
}
