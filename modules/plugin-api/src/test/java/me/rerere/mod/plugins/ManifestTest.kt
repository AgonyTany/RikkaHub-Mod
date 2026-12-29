package me.rerere.mod.plugins

import org.junit.Assert.*
import org.junit.Test

class ManifestTest {
    private val json = """{"id":"demo.search","name":"Search 工具","version":"1.10.0","api":1,"category":"TOOL","contributions":[{"key":"run","kind":"CHAT_TOOL","invocation":"LOAD"}]}"""
    @Test fun parseAndCompare() {
        val spec = PluginManifest.parse(json)
        assertEquals("Search 工具", spec.name)
        assertTrue(PluginManifest.meets(spec.version,"1.9.20"))
        assertTrue(PluginManifest.meets(spec.version,spec.version))
        assertFalse(PluginManifest.meets(spec.version,"2.0.0"))
    }
    @Test fun rejectInvalidContracts() {
        listOf(json.replace("demo.search","../x"), json.replace("demo.search","host.ui"),
            json.replace("1.10.0","1.0"), json.replace("\"api\":1","\"api\":2"),
            json.replace("CHAT_TOOL","UI"), json.replace("\"api\"","\"icon\":\"../x\",\"api\""),
            json.replace("\"api\"","\"unknown\":true,\"api\""), " ".repeat(65537)
        ).forEach { bad -> assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(bad) } }
    }
}
