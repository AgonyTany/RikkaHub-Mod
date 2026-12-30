package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.material3.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.zip.*
import java.io.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.ScriptRuntime

class ManagerTest {
    @get:Rule val ui=createComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private fun bundle(v:Int):ByteArray {
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { stream ->
            stream.putNextEntry(ZipEntry("plugin.json"))
            stream.write("""{"id":"fixture","name":"Fixture","api":1,"version":"1.0.$v","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"run","kind":"CHAT_TOOL","invocation":"LOAD"}]}""".toByteArray());stream.closeEntry()
            stream.putNextEntry(ZipEntry("scripts/run.js"));stream.write("x=>x".toByteArray());stream.closeEntry()
        };return output.toByteArray()
    }
    @Test fun managerLifecycle() {
        val root=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"manager").toFile()
        fun fresh():PluginLibrary { val reg=PluginRegistry();return PluginLibrary(root,reg,ScriptRuntime(app,reg)).also { it.load() } }
        val first=fresh(); first.install(bundle(0));first.toggle("fixture",true)
        val lib=fresh();assertTrue(lib.state.value.rows.single().version.enabled)
        lib.install(bundle(1),updateOf="fixture");assertFalse(lib.state.value.rows.single().version.enabled)
        lib.rollback("fixture");assertEquals("1.0.0",lib.state.value.rows.single().spec.version)
        val blob=File(root,"packages/${lib.state.value.rows.single().version.hash}.zip")
        val original=blob.readBytes();blob.writeText("corrupt")
        val affected=fresh();assertTrue(affected.state.value.error);assertTrue(affected.state.value.rows.isEmpty())
        affected.install(original);assertFalse(affected.state.value.error);assertEquals(1,affected.state.value.rows.size)
        lib.pin("fixture",true);assertTrue(runCatching { lib.install(bundle(2),updateOf="fixture") }.isFailure)
        ui.setContent { MaterialTheme(colorScheme=darkColorScheme()) { PluginManager(lib) {} } }
        ui.onNodeWithTag("toggle:fixture").performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(5000) { lib.state.value.rows.single().version.enabled }
        ui.onNodeWithTag("permissions").performClick();ui.onNodeWithText(app.getString(R.string.mod_apply)).performClick();ui.waitForIdle()
        ui.onNodeWithTag("row:fixture").performScrollTo().performClick()
        val digest=lib.state.value.rows.single().version.hash
        ui.onNodeWithText(digest).assertDoesNotExist()
        ui.onNodeWithTag("digest").performClick();ui.onNodeWithText(digest).assertExists()
        ui.onNodeWithTag("digest").performClick();ui.onNodeWithText(digest).assertDoesNotExist()
        ui.onNodeWithTag("remove").performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.mod_confirm)).performClick();ui.waitUntil(5000) { lib.state.value.rows.isEmpty() }
        assertTrue(fresh().state.value.rows.isEmpty())
        ui.onNodeWithTag("install").performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.mod_zip)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.mod_github)).assertIsDisplayed()
        root.deleteRecursively()
    }
}
