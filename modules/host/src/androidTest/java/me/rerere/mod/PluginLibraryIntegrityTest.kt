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
    private fun bundle(id:String,version:String="1.0.0",dependencies:String="{}"):ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use {zip->
            fun put(name:String,text:String) {
                zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()
            }
            put("plugin.json","""{"id":"$id","name":"$id","version":"$version","dependencies":$dependencies,"api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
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

    @Test fun failedDependencyKeepsOtherActiveRegistration() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"dependency-isolation").toFile()
        val registry=PluginRegistry()
        try {
            val lib=PluginLibrary(dir,registry,ScriptRuntime(app,registry))
            lib.install(bundle("stable"));lib.toggle("stable",true)
            lib.install(bundle("missing",dependencies="""{"absent":"1.0.0"}"""))
            val entry=registry.catalog().entries.single()
            val original=File(dir,"index.json").readBytes()
            assertThrows(IllegalArgumentException::class.java) { lib.toggle("missing",true) }
            assertEquals(entry,registry.catalog().entries.single())
            assertArrayEquals(original,File(dir,"index.json").readBytes())
            assertTrue(lib.state.value.rows.single{it.spec.id=="stable"}.version.enabled)
        } finally {registry.disableAll();dir.deleteRecursively()}
    }

    @Test fun failedIndexWriteDoesNotRestartAnUnchangedPlugin() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"index-write-fixture").toFile()
        val registry=PluginRegistry()
        try {
            val lib=PluginLibrary(dir,registry,ScriptRuntime(app,registry))
            lib.install(bundle("stable"));lib.toggle("stable",true)
            val entry=registry.catalog().entries.single()
            val index=File(dir,"index.json")
            val original=index.readBytes()
            assertTrue(index.delete());assertTrue(index.mkdir())
            try {
                assertTrue(runCatching { lib.pin("stable",true) }.isFailure)
                assertEquals(entry,registry.catalog().entries.single())
                assertFalse(lib.state.value.rows.single().version.pinned)
            } finally { assertTrue(index.delete());index.writeBytes(original) }
        } finally {registry.disableAll();dir.deleteRecursively()}
    }

    @Test fun quarantinedOlderVersionCannotReplaceAcceptedVersionOnRestart() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"duplicate-history-fixture").toFile()
        val first=PluginRegistry();val second=PluginRegistry();val third=PluginRegistry()
        try {
            val original=PluginLibrary(dir,first,ScriptRuntime(app,first))
            val current=bundle("history","2.0.0");val older=bundle("history","1.0.0")
            original.install(current);original.toggle("history",true);first.disableAll()
            val index=File(dir,"index.json");val data=Json.parseToJsonElement(index.readText()).jsonObject
            val digest=older.digest();File(dir,"packages/$digest.zip").writeBytes(older)
            val oldRow=buildJsonObject {put("id","history");put("hash",digest);put("enabled",true)}
            index.writeText(JsonObject(data+("items" to JsonArray(data.getValue("items").jsonArray+oldRow))).toString())
            val recovered=PluginLibrary(dir,second,ScriptRuntime(app,second))
            recovered.load()
            assertTrue(recovered.state.value.error)
            assertEquals("2.0.0",recovered.state.value.rows.single().spec.version)
            recovered.pin("history",true);second.disableAll()
            val restarted=PluginLibrary(dir,third,ScriptRuntime(app,third))
            restarted.load()
            assertEquals("2.0.0",restarted.state.value.rows.single().spec.version)
            assertTrue(restarted.state.value.rows.single().version.pinned)
        } finally {first.disableAll();second.disableAll();third.disableAll();dir.deleteRecursively()}
    }

    @Test fun missingLegacyHistoryNeverAutomaticallyEnablesAnotherVersion() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"missing-legacy-history").toFile()
        val first=PluginRegistry();val missing=PluginRegistry();val restartedRegistry=PluginRegistry()
        try {
            val original=PluginLibrary(dir,first,ScriptRuntime(app,first))
            original.install(bundle("history","2.0.0"));original.toggle("history",true);first.disableAll()
            val index=File(dir,"index.json");val data=Json.parseToJsonElement(index.readText()).jsonObject
            val oldRow=buildJsonObject {
                put("id","history");put("enabled",true);put("hash",bundle("history","1.0.0").digest())
            }
            // The other row's archive disappeared during interrupted cleanup. The
            // ambiguity is still visible in the declared record before reading any ZIP.
            index.writeText(JsonObject(data+("items" to JsonArray(listOf(oldRow)+data.getValue("items").jsonArray))).toString())
            val recovered=PluginLibrary(dir,missing,ScriptRuntime(app,missing))
            recovered.load()
            assertTrue(recovered.state.value.error)
            assertEquals("2.0.0",recovered.state.value.rows.single().spec.version)
            assertFalse(recovered.state.value.rows.single().version.enabled)
            assertTrue(missing.catalog().entries.isEmpty())
            recovered.pin("history",true)
            val stored=Json.parseToJsonElement(index.readText()).jsonObject.getValue("items").jsonArray
            assertEquals(2,stored.size)
            assertTrue(stored.last().jsonObject.getValue("quarantined").jsonPrimitive.boolean)
            assertEquals(oldRow.getValue("hash"),stored.last().jsonObject.getValue("hash"))
            val restarted=PluginLibrary(dir,restartedRegistry,ScriptRuntime(app,restartedRegistry))
            restarted.load()
            assertTrue(restartedRegistry.catalog().entries.isEmpty())
            restarted.toggle("history",true)
            assertEquals("2.0.0",restarted.state.value.rows.single().spec.version)
            assertEquals("history",restartedRegistry.catalog().entries.single().owner)
        } finally {first.disableAll();missing.disableAll();restartedRegistry.disableAll();dir.deleteRecursively()}
    }

    @Test fun referenceAvailabilityFollowsLibraryLifecycle() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"reference-availability").toFile()
        val registry=PluginRegistry()
        val selected=Mention("plugin","ref-fixture","ref-fixture")
        try {
            val lib=PluginLibrary(dir,registry,ScriptRuntime(app,registry))
            fun expect(available:Boolean) {
                val snapshot=lib.state.value
                assertEquals(registry.catalog().chatTools().map { it.owner }.toSet(),snapshot.activeToolOwners)
                val view=snapshot.referenceAvailability("MANUAL")
                assertEquals(if(available) listOf(selected) else emptyList<Mention>(),view.candidates)
                assertEquals(if(available) emptySet<String>() else setOf(selected.key),view.unavailable(listOf(selected)))
            }
            lib.install(bundle(selected.id));expect(false)
            lib.toggle(selected.id,true);expect(true)
            lib.pause(true);expect(false)
            lib.pause(false);expect(true)
            lib.toggle(selected.id,false);expect(false)
            lib.toggle(selected.id,true);expect(true)
            lib.remove(selected.id);expect(false)
            lib.install(bundle(selected.id));expect(false)
            lib.toggle(selected.id,true);expect(true)
        } finally { registry.disableAll();dir.deleteRecursively() }
    }

}
