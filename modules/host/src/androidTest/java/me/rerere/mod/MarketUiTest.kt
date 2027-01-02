package me.rerere.mod

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import me.rerere.mod.runtime.Outcome
import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.EmptyCoroutineContext

class MarketUiTest {
    // Use the actual queued v2 composition scheduler. Keep the prior input-mode
    // and test-environment timeout contract by using the explicit effect context.
    private val ui=createComposeRule(effectContext=EmptyCoroutineContext)
    // Keep fixture files until the Compose test rule has disposed its content,
    // even if an assertion fails.
    private val fixtureFiles=TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
    private var fixtureRegistry:PluginRegistry?=null
    private val registryCleanup=object:ExternalResource() {
        override fun after() {fixtureRegistry?.disableAll()}
    }
    private fun newRegistry()=PluginRegistry().also {fixtureRegistry=it}
    // Outer files -> registry -> Compose. Unwind in reverse on success or failure,
    // so a still-disposing UI cannot use torn-down plugin resources.
    @get:Rule val rules=RuleChain.outerRule(fixtureFiles).around(registryCleanup).around(ui)
    @Test fun marketInstallOffline() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=fixtureFiles.newFolder("market")
        val catalog=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val store=Marketplace(dir){catalog}
        val registry=newRegistry();val runtime=ScriptRuntime(app,registry);val lib=PluginLibrary(dir,registry,runtime)
        val delivered=java.util.concurrent.atomic.AtomicInteger(0)
        val disposed=java.util.concurrent.atomic.AtomicBoolean(false)
        val visible=mutableStateOf(true)
        ui.setContent {
            MaterialTheme {
                if(visible.value) {
                    DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                    MarketPage(LibraryState(),Marketplace.DEFAULT,{visible.value=false},custom=store,library=null,download={zip}) { item,bytes->
                        lib.install(bytes,item.repo,catalog=true)
                        delivered.incrementAndGet()
                        visible.value=false
                    }
                }
            }
        }
        ui.onNodeWithTag("sources").performClick()
        ui.onNodeWithTag("source-address").performTextInput("example/catalog")
        ui.onNodeWithTag("source-add").performScrollTo().performClick()
        ui.waitUntil(8000){ui.onAllNodesWithTag("market:local.text-count").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("market-search").performTextInput("Text")
        ui.onNodeWithTag("market:local.text-count").performScrollTo().performClick()
        ui.onNodeWithTag("market-install").performScrollTo().performClick()
        ui.waitUntil(8000){delivered.get()==1 && disposed.get() && lib.state.value.rows.size==1}
        ui.waitForIdle()
        ui.onNodeWithTag("market-install").assertDoesNotExist()
        ui.onNodeWithTag("market-search").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1,delivered.get())
            assertTrue(disposed.get())
            assertFalse(visible.value)
        }
        val row=lib.state.value.rows.single();assertEquals("example/catalog",row.version.origin);assertFalse(row.version.enabled)
        assertTrue(row.version.catalog)
        assertTrue(runCatching {lib.install(zip,row.version.origin,row.spec.id,false)}.isFailure)
        lib.toggle(row.spec.id,true)
        val out=runBlocking {runtime.invoke(registry.catalog().entries.single(),"""{"input":"A B"}""")}
        assertTrue((out as Outcome.Success).json.contains("\"characters\":3"))
    }

    @Test fun cachedDetailsBlockUpgradeUntilRefresh() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=fixtureFiles.newFolder("market-refresh")
        val index=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val repo=Marketplace.DEFAULT
        val item=Marketplace(dir){index}.load(repo).listings.single()
        val installed=Installed("a".repeat(64),origin=repo,catalog=true)
        val row=PluginRow(item.spec.copy(version="0.9.0"),installed,me.rerere.mod.runtime.Identity(item.spec.id,"b".repeat(64)))
        val online=java.util.concurrent.atomic.AtomicBoolean(false)
        val freshAuthor="Fresh catalog author"
        val refreshed=index.decodeToString().replace("\""+item.author+"\"","\""+freshAuthor+"\"").toByteArray()
        val store=Marketplace(dir){if(!online.get()) error("offline");refreshed}
        val delivered=java.util.concurrent.atomic.AtomicInteger(0)
        val disposed=java.util.concurrent.atomic.AtomicBoolean(false)
        val visible=mutableStateOf(true)
        ui.setContent {
            MaterialTheme {
                if(visible.value) {
                    DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                    // Match PluginPage: a successful installation leaves the market.
                    MarketPage(LibraryState(listOf(row)),repo,{visible.value=false},custom=store,download={zip}) { _,_->
                        delivered.incrementAndGet()
                        visible.value=false
                    }
                }
            }
        }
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
        // Delivery is reported inside the callback, before MarketPage finishes
        // its coroutine and the route is removed. Wait for actual composition exit.
        ui.waitUntil(8000){delivered.get()==1 && disposed.get()}
        ui.waitForIdle()
        ui.onNodeWithTag("market-install").assertDoesNotExist()
        ui.onNodeWithTag("market-search").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1,delivered.get())
            assertTrue(disposed.get())
            assertFalse(visible.value)
        }
    }

    @Test fun reviewBatchBeforeUpdating() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=fixtureFiles.newFolder("market-batch")
        val catalog=inst.context.assets.open("market/index.json").use {it.readBytes()}
        val zip=inst.context.assets.open("market/sample.b64").use {java.util.Base64.getDecoder().decode(it.readBytes())}
        val store=Marketplace(dir){catalog}
        val otherSource="example/alternate"
        store.saveSources(listOf(otherSource))
        val registry=newRegistry();val lib=PluginLibrary(dir,registry,ScriptRuntime(app,registry))
        val info=PluginPackage.read(zip)
        val bytes=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { out->
            out.putNextEntry(java.util.zip.ZipEntry("plugin.json"));out.write(info.source.replace("1.0.0","0.9.0").toByteArray());out.closeEntry()
            out.putNextEntry(java.util.zip.ZipEntry("scripts/count.js"));out.write("x=>x".toByteArray());out.closeEntry()
        }
        lib.install(bytes.toByteArray(),Marketplace.DEFAULT,catalog=true)
        val disposed=java.util.concurrent.atomic.AtomicBoolean(false)
        val visible=mutableStateOf(true)
        ui.setContent {
            MaterialTheme {
                if(visible.value) {
                    DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                    MarketPage(lib.state.value,Marketplace.DEFAULT,{visible.value=false},store,lib,{zip}) { _,_->error("unexpected single install") }
                }
            }
        }
        ui.waitUntil(8000){ui.onAllNodesWithTag("batch").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("batch").performClick()
        ui.onNodeWithText(app.getString(R.string.mod_cancel)).performClick()
        assertEquals("0.9.0",lib.state.value.rows.single().spec.version)
        ui.onNodeWithTag("batch").performClick()
        ui.onNodeWithText(app.getString(R.string.mod_confirm)).performClick()
        val summaryText=app.getString(R.string.market_batch)+" · 1 / 1"
        ui.waitUntil(8000){
            lib.state.value.rows.single().spec.version=="1.0.0" &&
                ui.onAllNodesWithText(summaryText).fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitForIdle()
        ui.onNodeWithText(summaryText).assertExists()
        ui.runOnIdle {
            assertEquals("1.0.0",lib.state.value.rows.single().spec.version)
            assertFalse(lib.state.value.rows.single().version.enabled)
        }
        fun switchSource(origin:String) {
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("market-source:$origin").performScrollTo().performClick()
            ui.waitUntil(8000) {
                ui.onAllNodesWithText(origin).fetchSemanticsNodes().isNotEmpty() &&
                    ui.onAllNodesWithTag("market:${info.spec.id}").fetchSemanticsNodes().isNotEmpty()
            }
            ui.waitForIdle()
            ui.onNodeWithText(summaryText).assertDoesNotExist()
        }
        // Both sources are backed by the same inert local catalog fixture; no new
        // install or update occurs on source navigation. A's old summary must not
        // appear on B, nor revive when A is selected at a new generation.
        switchSource(otherSource)
        switchSource(Marketplace.DEFAULT)
        lib.rollback(info.spec.id);assertEquals("0.9.0",lib.state.value.rows.single().spec.version)
        ui.onNodeWithContentDescription(app.getString(R.string.mod_back)).performClick()
        ui.waitUntil(8000){disposed.get()}
        ui.waitForIdle()
        ui.onNodeWithTag("market-search").assertDoesNotExist()
        ui.onNodeWithTag("batch").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(disposed.get())
            assertFalse(visible.value)
        }
    }
}
