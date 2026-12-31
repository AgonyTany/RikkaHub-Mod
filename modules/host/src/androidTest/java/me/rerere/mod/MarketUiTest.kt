package me.rerere.mod

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import me.rerere.mod.runtime.Outcome
import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*

class MarketUiTest {
    @get:Rule val ui=createComposeRule()
    @Test fun marketInstallOffline() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"market").toFile()
        val catalog=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val store=Marketplace(dir){catalog}
        val registry=PluginRegistry();val runtime=ScriptRuntime(app,registry);val lib=PluginLibrary(dir,registry,runtime)
        try {
            ui.setContent {MaterialTheme {MarketPage(LibraryState(),Marketplace.DEFAULT,{},store,{zip}) { item,bytes->lib.install(bytes,item.repo) }}}
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("source-address").performTextInput("example/catalog")
            ui.onNodeWithTag("source-add").performScrollTo().performClick()
            ui.waitUntil(8000){ui.onAllNodesWithTag("market:local.text-count").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("market-search").performTextInput("Text")
            ui.onNodeWithTag("market:local.text-count").performScrollTo().performClick()
            ui.onNodeWithTag("market-install").performScrollTo().performClick()
            ui.waitUntil(8000){lib.state.value.rows.size==1}
            val row=lib.state.value.rows.single();assertEquals("example/catalog",row.version.origin);assertFalse(row.version.enabled)
            lib.toggle(row.spec.id,true)
            val out=runBlocking {runtime.invoke(registry.catalog().entries.single(),"""{"input":"A B"}""")}
            assertTrue((out as Outcome.Success).json.contains("\"characters\":3"))
        } finally {registry.disableAll();dir.deleteRecursively()}
    }
}
