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
            ui.setContent {MaterialTheme {MarketPage(LibraryState(),Marketplace.DEFAULT,{},custom=store,library=null,download={zip}) { item,bytes->lib.install(bytes,item.repo,catalog=true) }}}
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("source-address").performTextInput("example/catalog")
            ui.onNodeWithTag("source-add").performScrollTo().performClick()
            ui.waitUntil(8000){ui.onAllNodesWithTag("market:local.text-count").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("market-search").performTextInput("Text")
            ui.onNodeWithTag("market:local.text-count").performScrollTo().performClick()
            ui.onNodeWithTag("market-install").performScrollTo().performClick()
            ui.waitUntil(8000){lib.state.value.rows.size==1}
            val row=lib.state.value.rows.single();assertEquals("example/catalog",row.version.origin);assertFalse(row.version.enabled)
            assertTrue(row.version.catalog)
            assertTrue(runCatching {lib.install(zip,row.version.origin,row.spec.id,false)}.isFailure)
            lib.toggle(row.spec.id,true)
            val out=runBlocking {runtime.invoke(registry.catalog().entries.single(),"""{"input":"A B"}""")}
            assertTrue((out as Outcome.Success).json.contains("\"characters\":3"))
        } finally {registry.disableAll();dir.deleteRecursively()}
    }

    @Test fun cachedDetailsBlockUpgradeUntilRefresh() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"market-refresh").toFile()
        val index=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val repo=Marketplace.DEFAULT
        try {
            val item=Marketplace(dir){index}.load(repo).listings.single()
            val installed=Installed("a".repeat(64),origin=repo,catalog=true)
            val row=PluginRow(item.spec.copy(version="0.9.0"),installed,me.rerere.mod.runtime.Identity(item.spec.id,"b".repeat(64)))
            val online=java.util.concurrent.atomic.AtomicBoolean(false)
            val freshAuthor="Fresh catalog author"
            val refreshed=index.decodeToString().replace("\""+item.author+"\"","\""+freshAuthor+"\"").toByteArray()
            val store=Marketplace(dir){if(!online.get()) error("offline");refreshed}
            val delivered=java.util.concurrent.atomic.AtomicInteger(0)
            ui.setContent {MaterialTheme {MarketPage(LibraryState(listOf(row)),repo,{},custom=store,download={zip}) { _,_->delivered.incrementAndGet(); Unit }}}
            val tag="market:${item.spec.id}"
            fun openDetails() {
                ui.waitUntil(8000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag(tag).performScrollTo().performClick()
            }
            openDetails()
            ui.onNodeWithTag("market-install").performScrollTo().assertIsNotEnabled()
            assertEquals(0,delivered.get())
            ui.onNodeWithContentDescription(app.getString(R.string.mod_back)).performClick()
            online.set(true)
            ui.onNodeWithText(app.getString(R.string.market_refresh)).performScrollTo().performClick()
            ui.waitUntil(8000){ui.onAllNodesWithText(freshAuthor,substring=true).fetchSemanticsNodes().isNotEmpty()}
            openDetails()
            ui.onNodeWithTag("market-install").performScrollTo().assertIsEnabled().performClick()
            ui.waitUntil(8000){delivered.get()==1}
        } finally {dir.deleteRecursively()}
    }

    @Test fun reviewBatchBeforeUpdating() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"market-batch").toFile()
        val catalog=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val store=Marketplace(dir){catalog}
        val registry=PluginRegistry();val lib=PluginLibrary(dir,registry,ScriptRuntime(app,registry))
        val info=PluginPackage.read(zip)
        val bytes=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { out->
            out.putNextEntry(java.util.zip.ZipEntry("plugin.json"));out.write(info.source.replace("1.0.0","0.9.0").toByteArray());out.closeEntry()
            out.putNextEntry(java.util.zip.ZipEntry("scripts/count.js"));out.write("x=>x".toByteArray());out.closeEntry()
        }
        try {
            lib.install(bytes.toByteArray(),Marketplace.DEFAULT,catalog=true)
            ui.setContent {MaterialTheme {MarketPage(lib.state.value,Marketplace.DEFAULT,{},store,lib,{zip}) { _,_->error("unexpected single install") }}}
            ui.waitUntil(8000){ui.onAllNodesWithTag("batch").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("batch").performClick()
            ui.onNodeWithText(app.getString(R.string.mod_cancel)).performClick()
            assertEquals("0.9.0",lib.state.value.rows.single().spec.version)
            ui.onNodeWithTag("batch").performClick()
            ui.onNodeWithText(app.getString(R.string.mod_confirm)).performClick()
            ui.waitUntil(8000){lib.state.value.rows.single().spec.version=="1.0.0"}
            assertFalse(lib.state.value.rows.single().version.enabled)
            lib.rollback(info.spec.id);assertEquals("0.9.0",lib.state.value.rows.single().spec.version)
        } finally {registry.disableAll();dir.deleteRecursively()}
    }
}
