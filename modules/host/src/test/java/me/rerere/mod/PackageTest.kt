package me.rerere.mod

import org.junit.Test
import org.junit.Assert.*
import java.util.zip.*
import java.io.ByteArrayOutputStream

class PackageTest {
    private fun bundle(key:String="scripts/run.js",content:String="x=>x"): ByteArray {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun write(path:String, data:String){ z.putNextEntry(ZipEntry(path));z.write(data.toByteArray());z.closeEntry() }
            write("plugin.json","""{"id":"test","name":"Test","api":1,"version":"1.0.0","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"run","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            write(key,content)
        }
        return out.toByteArray()
    }
    @Test fun readPackage() { assertEquals("x=>x",PluginPackage.read(bundle()).handlers["run"]) }
    @Test fun rejectInvalidPackages() {
        for (payload in listOf(bundle("../bad.js"),bundle(content="x".repeat(100000)),bundle().dropLast(22).toByteArray(),bundle(content=""))) {
            assertTrue(runCatching {PluginPackage.read(payload)}.isFailure)
        }
    }
    @Test fun validateOrigin() {
        assertEquals("example/demo",GitHubSource.normalize("https://github.com/example/demo.git"))
        for (input in listOf("http://example.org","owner/../demo","https://github.com@evil.site/a/b","a/b?url=foo")) {
            assertThrows(IllegalArgumentException::class.java) { GitHubSource.normalize(input) }
        }
    }
}
