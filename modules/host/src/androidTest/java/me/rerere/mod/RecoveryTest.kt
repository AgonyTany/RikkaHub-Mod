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
            val preview=CrashReport.persist(app,"main",exception);assertTrue(preview.contains("fixture-cause"))
            val destination=File(dir,"export.txt");CrashReport.export(app,Uri.fromFile(destination),preview)
            val full=destination.readText();assertTrue(full.length>8000);assertTrue(full.contains("method599"));assertFalse(full.contains("fixture-password"))
        } finally { Recovery.release(app);dir.deleteRecursively() }
    }
}
