package me.rerere.mod

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ManagerUsabilityTest {
    @get:Rule val ui=createComposeRule()
    @Test fun narrowManagerReadableAndPermissionCancel() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"manager-narrow").toFile()
        val registry=PluginRegistry()
        val runtime=ScriptRuntime(app,registry)
        val lib=PluginLibrary(dir,registry,runtime)
        val name="A deliberately long plugin title that should still be readable in a narrow settings screen with enlarged text"
        val id="narrow.fixture"
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use {zip ->
            zip.putNextEntry(ZipEntry("plugin.json"))
            zip.write(buildJsonObject {
                put("id",id);put("name",name);put("version","1.0.0");put("api",1);put("category","TOOL")
                putJsonArray("permissions"){add(JsonPrimitive("script.run"))}
                putJsonArray("contributions"){addJsonObject {put("key","echo");put("kind","CHAT_TOOL");put("invocation","LOAD")}}
            }.toString().toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("scripts/echo.js"));zip.write("x=>x".toByteArray());zip.closeEntry()
        }
        try {
            lib.install(bytes.toByteArray())
            val policy=runtime.permissions.snapshot()
            ui.setContent {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                    MaterialTheme {
                        Box(Modifier.width(260.dp).fillMaxHeight()) {PluginManager(lib) {}}
                    }
                }
            }
            ui.onNodeWithTag("plugins").performScrollToNode(hasTestTag("toggle:$id"))
            val toggle=ui.onNodeWithTag("toggle:$id").assert(hasContentDescription(name)).assertIsOff()
            toggle.performClick()
            ui.waitUntil(8000){lib.state.value.rows.single().version.enabled}
            ui.onNodeWithTag("toggle:$id").assertIsOn()
            ui.onNodeWithTag("row:$id").performClick()
            ui.onNodeWithTag("plugins").performScrollToNode(hasTestTag("plugin-detail-name"))
            ui.onNodeWithTag("plugin-detail-name").assertIsDisplayed().assert(hasText(name))
            ui.onNodeWithTag("permissions").performClick()
            val old=app.getString(R.string.mod_inherit)
            val developer=app.getString(R.string.mod_developer)
            val radio=SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
            val inherited=ui.onNode(hasText(old) and radio).performScrollTo().assertIsSelected()
            inherited.assert(hasClickAction())
            ui.onNode(hasText(developer) and radio).performScrollTo().performClick().assertIsSelected()
            ui.onNodeWithContentDescription(app.getString(R.string.mod_back)).performClick()
            assertEquals(policy,runtime.permissions.snapshot())
            ui.onNodeWithTag("permissions").performClick()
            ui.onNode(hasText(old) and radio).assertIsSelected()
        } finally {registry.disableAll();dir.deleteRecursively()}
    }
}
