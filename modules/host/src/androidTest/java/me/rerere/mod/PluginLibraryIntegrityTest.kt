package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import org.junit.Assert.*
import org.junit.Test

class PluginLibraryIntegrityTest {
    private fun bundle(id:String):ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use {zip->
            fun put(name:String,text:String) {
                zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()
            }
            put("plugin.json","""{"id":"$id","name":"$id","version":"1.0.0","api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            put("scripts/main.js","x=>x")
        }
        return bytes.toByteArray()
    }

    @Test fun corruptHistoryRecordIsQuarantinedAndRepairable() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"history-integrity").toFile()
        val first=PluginRegistry()
        val second=PluginRegistry()
        try {
            val library=PluginLibrary(dir,first,ScriptRuntime(app,first))
            val good="history-good";val bad="history-bad"
            val goodZip=bundle(good);val badZip=bundle(bad)
            for((id,zip) in listOf(good to goodZip,bad to badZip)) {
                library.install(zip);library.toggle(id,true)
            }
            first.disableAll()
            val index=File(dir,"index.json")
            val data=Json.parseToJsonElement(index.readText()).jsonObject
            val rows=data.getValue("items").jsonArray.map {
                val row=it.jsonObject
                if(row.getValue("id").jsonPrimitive.content==bad) JsonObject(row+("previous" to JsonPrimitive("damaged-index"))) else row
            }
            index.writeText(JsonObject(data+("items" to JsonArray(rows))).toString())
            val reopened=PluginLibrary(dir,second,ScriptRuntime(app,second))
            reopened.load()
            assertTrue(reopened.state.value.error)
            assertEquals(listOf(good),reopened.state.value.rows.map {it.spec.id})
            assertEquals(good,second.catalog().entries.single().owner)
            reopened.install(badZip)
            assertFalse(reopened.state.value.error)
            assertFalse(reopened.state.value.rows.single {it.spec.id==bad}.version.enabled)
            reopened.remove(bad)
            assertEquals(good,second.catalog().entries.single().owner)
            assertEquals(good,reopened.state.value.rows.single().spec.id)
        } finally {first.disableAll();second.disableAll();dir.deleteRecursively()}
    }
}
