package me.rerere.mod

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import me.rerere.mod.plugins.Kind
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.Access
import me.rerere.mod.runtime.ScriptRuntime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder

class CompatibleInstallUiTest {
    private val ui = createComposeRule(effectContext = EmptyCoroutineContext)
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val registry = PluginRegistry()
    private val effectOwner = AtomicReference<Job?>()
    private var effectClock: MainTestClock? = null
    private var resourcesReleased = false
    private val fixtureFiles = object : TemporaryFolder(app.cacheDir) {
        override fun after() {
            // An actual failed drain must not delete files beneath a live IO
            // operation. Leave this isolated fixture for diagnosis in that case.
            if (resourcesReleased) super.after()
        }
    }
    private val registryCleanup = object : ExternalResource() {
        override fun after() {
            // The inner Compose rule has disposed its UI and cancelled the recomposer.
            // A blocking ContentResolver read/install on IO may return after its
            // final scheduler pass. Drive only the existing due continuations on
            // the original UI test clock until its cancelled owner really completes.
            effectOwner.get()?.let { owner ->
                val clock = checkNotNull(effectClock)
                try {
                    runBlocking {
                        withTimeout(8000) {
                            while (!owner.isCompleted) {
                                clock.advanceTimeBy(0L, ignoreFrameDuration = true)
                                if (!owner.isCompleted) delay(10)
                            }
                            owner.join()
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw AssertionError("Compat fixture IO did not drain after UI disposal; retained fixture: ${fixtureFiles.root}", e)
                }
            }
            registry.disableAll()
            resourcesReleased = true
        }
    }
    @get:Rule val rules = RuleChain.outerRule(fixtureFiles).around(registryCleanup).around(ui)

    // Use the same OpenDocument result and ContentResolver reader as the real sheet,
    // without invoking a system DocumentsUI whose layout varies between devices.
    private fun showManager(lib: PluginLibrary, document: File) {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
                ) {
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, contract.createIntent(app, input).action)
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(document)))
                }
            }
        }
        effectClock = ui.mainClock
        ui.setContent {
            val ownerJob = rememberCompositionContext().effectCoroutineContext.job
            SideEffect { effectOwner.set(ownerJob) }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme { PluginManager(lib) {} }
            }
        }
    }

    private fun selectDocument() {
        ui.onNodeWithTag("install").performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.mod_zip)).performClick()
    }

    private fun withZip(unsupported: Boolean = false, invalidNative:Boolean=false, check: (PluginLibrary, PluginRegistry) -> Unit) {
        val root = fixtureFiles.newFolder("compat-import")
        val zip = File(root, "local.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            fun put(path: String, text: String) {
                out.putNextEntry(ZipEntry(path)); out.write(text.toByteArray()); out.closeEntry()
            }
            if(invalidNative) put("plugin.json", """{"id":"broken"}""") else {
                put(".claude-plugin/plugin.json", """{"name":"local-manual","version":"1.0.0"}""")
                put("skills/read-note/SKILL.md", "---\nname: read-note\ndescription: Read a note\n---\nSummarize the supplied note.")
                if (unsupported) put("hooks/hooks.json", "{}")
            }
        }
        val lib = PluginLibrary(File(root, "store"), registry, ScriptRuntime(app, registry))
        showManager(lib, zip)
        check(lib, registry)
    }

    @Test fun localCompatiblePreviewThenInstall() = withZip { lib, registry ->
        val preview = app.getString(R.string.mod_compat_preview)
        fun awaitPreview() {
            ui.waitUntil(8000) { ui.onAllNodesWithText(preview).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(preview).performScrollTo().assertIsDisplayed()
        }
        selectDocument()
        awaitPreview()
        assertTrue(lib.state.value.rows.isEmpty())
        ui.onNodeWithText(app.getString(R.string.mod_cancel)).performClick()
        ui.onNodeWithText(preview).assertDoesNotExist()
        assertTrue(lib.state.value.rows.isEmpty())

        selectDocument()
        awaitPreview()
        ui.onNode(hasText(app.getString(R.string.mod_install)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(8000) { lib.state.value.rows.size == 1 }
        val row = lib.state.value.rows.single()
        assertTrue(row.spec.id.startsWith("compat.claude."))
        assertEquals(listOf(Access.RUN.key), row.spec.permissions)
        assertEquals(Kind.SKILL, row.spec.contributions.single().kind)
        assertNull(row.version.origin)
        assertFalse(row.version.catalog)
        assertFalse(row.version.enabled)
        assertTrue(registry.catalog().entries.isEmpty())
    }

    @Test fun unsupportedLocalArchiveDoesNotInstall() = withZip(unsupported = true) { lib, _ ->
        selectDocument()
        val message = app.getString(R.string.mod_compat_unsupported)
        ui.waitUntil(8000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(message).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.mod_review)).assertDoesNotExist()
        assertTrue(lib.state.value.rows.isEmpty())
    }

    @Test fun corruptNativeZipUsesOriginalError() = withZip(invalidNative = true) { lib, _ ->
        selectDocument()
        val message=app.getString(R.string.mod_invalid)
        ui.waitUntil(8000) {ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText(message).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.mod_compat_unsupported)).assertDoesNotExist()
        assertTrue(lib.state.value.rows.isEmpty())
    }

}
