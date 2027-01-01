package me.rerere.mod

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runners.model.MultipleFailureException

class PermissionEditorUiTest {
    private val ui=createComposeRule()
    private val fixtureFiles=TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    private val fixtureRegistries=mutableListOf<PluginRegistry>()
    private val registryCleanup=object:ExternalResource() {
        override fun after() {
            // Stop every fixture registry before releasing its files. Report, rather
            // than swallow, any teardown failure, while still stopping the others.
            val failures=mutableListOf<Throwable>()
            for(registry in fixtureRegistries.asReversed()) {
                try {registry.disableAll()} catch(failure:Throwable) {failures.add(failure)}
            }
            MultipleFailureException.assertEmpty(failures)
        }
    }
    private fun newRegistry()=PluginRegistry().also{fixtureRegistries.add(it)}
    // Unwind Compose -> registries -> files, also if a test assertion fails.
    @get:Rule val rules=RuleChain.outerRule(fixtureFiles).around(registryCleanup).around(ui)

    private fun plugin(id:String,version:String):ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip->
            fun put(name:String,text:String) {
                zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()
            }
            put("plugin.json","""{"id":"$id","name":"Fixture $version","version":"$version","api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            put("scripts/main.js","x=>x")
        }
        return bytes.toByteArray()
    }

    private fun fixtureContext(app:Context,root:File):Context=object:ContextWrapper(app) {
        override fun getApplicationContext():Context=this
        override fun getFilesDir()=File(root,"files").apply{mkdirs()}
        override fun getNoBackupFilesDir()=File(root,"local").apply{mkdirs()}
    }

    @Test fun openEditorKeepsOriginalSubjectWhenPackageChangesAndRejectsSave() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val root=fixtureFiles.newFolder("permission-edit")
        val context=fixtureContext(app,root)
        val registry=newRegistry();val runtime=ScriptRuntime(context,registry)
        val lib=PluginLibrary(File(context.filesDir,"plugins"),registry,runtime)
        val id="permission.fixture"
        lib.install(plugin(id,"1.0.0"))
        val original=lib.state.value.rows.single().subject
        val visible=mutableStateOf(true)
        val disposed=AtomicBoolean(false)
        ui.setContent { MaterialTheme {
            if(visible.value) {
                DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                PluginManager(lib) {visible.value=false}
            }
        } }
        ui.onNodeWithTag("row:$id").performClick()
        ui.onNodeWithTag("permissions").performClick()
        ui.onNodeWithText("Fixture 1.0.0").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.mod_developer)).performScrollTo().performClick()
        // A normal package update occurs while this editor is still open.
        lib.install(plugin(id,"1.0.1"),updateOf=id)
        val current=lib.state.value.rows.single().subject
        assertNotEquals(original,current)
        ui.onNodeWithText("Fixture 1.0.0").assertIsDisplayed()
        ui.onNodeWithText("Fixture 1.0.1").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.mod_apply)).performClick()
        val stale=app.getString(R.string.mod_policy_stale)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(stale).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(stale).assertIsDisplayed()
        assertEquals(Policy(),runtime.permissions.snapshot())
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasTestTag("permissions").and(isEnabled())).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("permissions").assertIsEnabled().performClick()
        ui.onNodeWithText("Fixture 1.0.1").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.mod_developer)).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.mod_apply)).performClick()
        ui.waitUntil(5_000) { runtime.permissions.snapshot().plugins[current.key]?.mode==Mode.DEVELOPER }
        assertFalse(runtime.permissions.snapshot().plugins.containsKey(original.key))
        assertEquals(Mode.STANDARD,runtime.permissions.snapshot().mode)
        // The policy write is earlier than the Compose operation's finally/busy=false.
        // Wait for the returned detail page's real permission action to be enabled.
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasTestTag("permissions").and(isEnabled())).fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitForIdle()
        ui.onNodeWithTag("permissions").assertIsEnabled()
        ui.onNodeWithTag("plugin-detail-name").assertTextEquals("Fixture 1.0.1")
        val backLabel=app.getString(R.string.mod_back)
        ui.onNodeWithContentDescription(backLabel).performClick()
        ui.onNodeWithTag("row:$id").assertExists()
        ui.onNodeWithContentDescription(backLabel).performClick()
        ui.waitUntil(5_000){disposed.get()}
        ui.waitForIdle()
        ui.onNodeWithTag("plugins").assertDoesNotExist()
        ui.runOnIdle {assertTrue(disposed.get());assertFalse(visible.value)}
    }
    @Test fun legacySystemCopyOfEnabledPluginAndPolicyRequiresReviewAndRemainsPaused() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val root=fixtureFiles.newFolder("permission-transfer")
        val src=fixtureContext(app,File(root,"source"))
        val dst=fixtureContext(app,File(root,"destination"))
        val old=newRegistry();val restored=newRegistry()
        val liveRuntime=ScriptRuntime(src,old)
        val live=PluginLibrary(File(src.filesDir,"plugins"),old,liveRuntime)
        val id="transfer.fixture"
        live.install(plugin(id,"1.0.0"));live.toggle(id,true)
        assertEquals(id,old.catalog().entries.single().owner)
        liveRuntime.permissions.replace(Policy(defaults=mapOf(Access.CHAT.key to Choice.ALLOW)))
        // A synthetic old OS snapshot contains ordinary app files only, not local markers.
        File(src.filesDir,"plugins").copyRecursively(File(dst.filesDir,"plugins"))
        File(src.filesDir,"plugin-permissions-v1.json").copyTo(File(dst.filesDir,"plugin-permissions-v1.json"))
        val restoredRuntime=ScriptRuntime(dst,restored)
        val library=PluginLibrary(File(dst.filesDir,"plugins"),restored,restoredRuntime)
        library.load()
        assertFalse(restoredRuntime.permissions.isHealthy())
        assertTrue(library.state.value.paused)
        assertTrue(library.state.value.error)
        assertEquals(id,library.state.value.rows.single().spec.id)
        assertTrue(restored.catalog().entries.isEmpty())
        library.recoverPermissions()
        assertTrue(restoredRuntime.permissions.isHealthy())
        assertTrue(library.state.value.paused)
        assertTrue(restored.catalog().entries.isEmpty())
        assertEquals(Choice.ASK,restoredRuntime.permissions.snapshot().defaults[Access.RUN.key])
        assertFalse(restoredRuntime.permissions.snapshot().defaults.containsKey(Access.CHAT.key))
    }
}
