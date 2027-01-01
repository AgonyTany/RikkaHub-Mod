package me.rerere.mod

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.zip.*

class RecoveryTest {
    @Test fun persistentFailureIsIsolated() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val root=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"breaker").toFile()
        fun plugin(id:String):ByteArray {
            val output=java.io.ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("plugin.json"))
                zip.write("""{"id":"$id","name":"$id","version":"1.0.0","api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"test","kind":"CHAT_TOOL","invocation":"LOAD"}]}""".toByteArray());zip.closeEntry()
                zip.putNextEntry(ZipEntry("scripts/test.js"));zip.write("x=>{throw Error('fixture-secret')}".toByteArray());zip.closeEntry()
            };return output.toByteArray()
        }
        try {
            val registry=PluginRegistry();val rt=ScriptRuntime(app,registry);val lib=PluginLibrary(root,registry,rt)
            for(id in listOf("bad","good")) {lib.install(plugin(id));lib.toggle(id,true)}
            val target=registry.catalog().entries.single { it.owner=="bad" }
            kotlinx.coroutines.runBlocking {
                repeat(3) { assertEquals(me.rerere.mod.runtime.Outcome.Failure(me.rerere.mod.runtime.Fault.SCRIPT),rt.invoke(target,"{}")) }
            }
            assertEquals("good",registry.catalog().entries.single().owner)
            assertFalse(File(root,"index.json").readText().contains("fixture-secret"))
            val next=PluginRegistry();val reopened=PluginLibrary(root,next,ScriptRuntime(app,next));reopened.load()
            assertEquals("good",next.catalog().entries.single().owner)
            assertNotNull(reopened.state.value.rows.single {it.spec.id=="bad"}.version.fault)
            reopened.toggle("bad",true);assertEquals(2,next.catalog().entries.size)
            assertNull(reopened.state.value.rows.single {it.spec.id=="bad"}.version.fault)
        } finally { root.deleteRecursively() }
    }
    @Test fun frozenStartRollbackAndReport() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"recovery").toFile()
        fun library(reg:PluginRegistry)=PluginLibrary(dir,reg,ScriptRuntime(app,reg))
        fun bundle(v:Int):ByteArray {
            val bytes=java.io.ByteArrayOutputStream()
            ZipOutputStream(bytes).use { z ->
                z.putNextEntry(ZipEntry("plugin.json"))
                z.write("""{"id":"test","name":"demo","version":"1.0.$v","api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"tool","kind":"CHAT_TOOL","invocation":"LOAD"}]}""".toByteArray());z.closeEntry()
                z.putNextEntry(ZipEntry("scripts/tool.js"));z.write("x=>x".toByteArray());z.closeEntry()
            };return bytes.toByteArray()
        }
        try {
            val first=library(PluginRegistry());first.install(bundle(1));first.install(bundle(2),updateOf="test");first.toggle("test",true)
            Recovery.freeze(app);assertTrue(Recovery.blocked(app))
            val reg=PluginRegistry();val safe=library(reg);safe.emergencyPause();assertTrue(reg.catalog().entries.isEmpty())
            safe.rollback("test");assertEquals("1.0.1",safe.state.value.rows.single().spec.version)
            assertFalse(safe.state.value.rows.single().version.enabled);assertTrue(reg.catalog().entries.isEmpty())
            Recovery.resume(app,safe);assertFalse(Recovery.blocked(app));assertTrue(reg.catalog().entries.isEmpty())
            val exception=IllegalArgumentException("password=fixture-password",IllegalStateException("fixture-cause"))
            exception.stackTrace=Array(600){StackTraceElement("demo","method$it","Demo.kt",it)}
            val preview=CrashReport.persist(app,"main",exception)
            assertTrue(preview.contains("Root cause: java.lang.IllegalStateException"));assertFalse(preview.contains("fixture-cause"))
            assertEquals(preview,CrashReport.safePreview(app,preview))
            val destination=File(dir,"export.txt");CrashReport.export(app,Uri.fromFile(destination),preview)
            val full=destination.readText();assertTrue(full.length>8000);assertTrue(full.contains("method599"));assertFalse(full.contains("fixture-password"));assertFalse(full.contains("fixture-cause"))
            val old="Root cause: java.lang.IllegalStateException: ordinary external diagnostic body"
            val sanitized=CrashReport.safePreview(app,old)
            assertNotNull(sanitized);assertFalse(checkNotNull(sanitized).contains("ordinary external diagnostic body"))
            val omitted=File(dir,"legacy.txt");CrashReport.export(app,Uri.fromFile(omitted),old)
            assertFalse(omitted.readText().contains("ordinary external diagnostic body"))
            assertTrue(omitted.readText().contains("omitted for privacy"))
        } finally { Recovery.release(app);dir.deleteRecursively() }
    }
}
