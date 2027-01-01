package me.rerere.mod

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Actual MarketPage interactions, with ordinary synthetic catalog/file operations. */
@OptIn(ExperimentalCoroutinesApi::class)
class MarketSourceUiTest {
    // Supply the clock's scheduler only. The existing Compose rule still chooses its dispatcher.
    // A canceled synchronous Dispatchers.IO child may return after the rule's own last scheduler run.
    private val fixtureScheduler=TestCoroutineScheduler()
    private val ui=createComposeRule(effectContext=fixtureScheduler)
    private val fixtureFiles=TemporaryFolder.builder()
        .parentFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        .assureDeletion().build()
    private val fixtureIo=FixtureIoCompletion()

    // The outer file owner explicitly awaits the canceled composition's real child-job completion.
    // An assertion/teardown error is never swallowed, nor are files removed on an unconfirmed drain.
    private val fileOwner=TestRule { statement,_ ->
        object:Statement() {
            override fun evaluate() {
                val failures=mutableListOf<Throwable>()
                fixtureFiles.create()
                try {statement.evaluate()} catch(failure:Throwable) {failures.add(failure)}
                try {
                    fixtureIo.finish(fixtureScheduler)
                    fixtureFiles.delete()
                } catch(failure:Throwable) {failures.add(failure)}
                MultipleFailureException.assertEmpty(failures)
            }
        }
    }
    @get:Rule val rules=RuleChain.outerRule(fileOwner).around(ui)

    private class FixtureIoCompletion {
        private val lock=Any()
        private var owner:Job?=null
        private var closing=false

        // This executes before mounting MarketPage, not as a post-callback receipt.
        fun register(job:Job) = synchronized(lock) {
            check(!closing) {"Market fixture is already closing"}
            check(owner==null || owner===job) {"Market fixture changed coroutine owner"}
            owner=job
        }

        fun finish(scheduler:TestCoroutineScheduler) {
            val job=synchronized(lock) {closing=true;owner} ?: return
            // The inner Compose rule requests cancellation. Make it explicit/idempotent and
            // join the same owner, including synchronous I/O still saving a catalog after fetch.
            job.cancel()
            runBlocking {
                withTimeout(15_000L) {
                    while(!job.isCompleted) {
                        scheduler.runCurrent() // resume cancellation continuations at the current test time
                        if(!job.isCompleted) delay(1L)
                    }
                    job.join()
                }
            }
        }
    }
    private class Route {
        val visible=mutableStateOf(true)
        val disposed=AtomicBoolean(false)
    }
    private val a="one/catalog"
    private val b="two/catalog"
    private val default=Marketplace.DEFAULT
    private fun fixtureIndex()=InstrumentationRegistry.getInstrumentation().context.assets.open("market/index.json").use{it.readBytes()}
    private fun indexFor(bytes:ByteArray,repo:String):ByteArray {
        val author=Marketplace.parse(default,bytes).single().author
        return bytes.decodeToString().replace("\"$author\"","\"Source $repo\"").toByteArray()
    }
    private fun waitForRepo(repo:String) {
        ui.waitUntil(8000){ui.onAllNodesWithText("Source $repo",substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Source $repo",substring=true).performScrollTo().assertIsDisplayed()
    }

    private fun showMarket(store:Marketplace,initial:String,
                           sourceEdit:(Marketplace,MarketSourceEdit)->MarketSourcesSnapshot):Route {
        val route=Route()
        ui.setContent { MaterialTheme {
            if(route.visible.value) {
                // Pinned Compose creates rememberCoroutineScope as a child of the composition
                // effect Job; MarketPage's own scope and LaunchedEffect share that owner.
                val mountScope=rememberCoroutineScope()
                remember(mountScope) {
                    val job=requireNotNull(mountScope.coroutineContext[Job])
                    fixtureIo.register(requireNotNull(job.parent))
                }
                DisposableEffect(Unit) { onDispose { route.disposed.set(true) } }
                MarketPage(LibraryState(),initial,{route.visible.value=false},custom=store,sourceEdit=sourceEdit) {
                    _,_->error("No install in source edit fixture")
                }
            }
        } }
        return route
    }
    private fun back() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        ui.onNodeWithContentDescription(app.getString(R.string.mod_back)).performClick()
    }
    private fun leaveMarket(route:Route) {
        // The catalog's normal Back action removes the mounted route.
        back()
        ui.waitUntil(8000){route.disposed.get()}
        ui.waitForIdle()
        ui.onNodeWithTag("market-search").assertDoesNotExist()
        ui.onNodeWithTag("source-address").assertDoesNotExist()
        ui.runOnIdle { assertTrue(route.disposed.get());assertFalse(route.visible.value) }
    }
    // The blocking synthetic fetch callback returns before Marketplace.load parses and
    // atomically publishes its cache. Wait for the real committed bytes, not that callback.
    private fun waitForCache(dir:File,repo:String,expected:ByteArray) {
        val cache=File(dir,"${repo.toByteArray().digest()}.json")
        ui.waitUntil(8000){cache.isFile && cache.readBytes().contentEquals(expected)}
    }

    @Test fun sourceDeleteAndReaddCanBeQueuedBeforeFirstCommit() {
        val dir=fixtureFiles.newFolder("market-edit-queue")
        val bytes=fixtureIndex()
        val store=Marketplace(dir){indexFor(bytes,it)}
        store.saveSources(listOf(a,b))
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val writes=AtomicInteger()
        try {
            val route=showMarket(store,a) {market,action ->
                if(action is MarketSourceEdit.Remove){entered.countDown();check(release.await(15,TimeUnit.SECONDS))}
                market.editSource(action).also{writes.incrementAndGet()}
            }
            waitForRepo(a)
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("market-remove:$a").performScrollTo().performClick()
            assertTrue(entered.await(8,TimeUnit.SECONDS))
            ui.onNodeWithTag("source-address").performScrollTo().performTextInput(a.uppercase())
            ui.onNodeWithTag("source-add").performScrollTo().performClick()
            release.countDown()
            ui.waitUntil(8000){writes.get()==2}
            waitForRepo(a.uppercase())
            assertEquals(listOf(default,b,a.uppercase()),store.sources())
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("market-source:${a.uppercase()}").assertExists()
            ui.onNodeWithTag("market-source:$a").assertDoesNotExist()
            back() // close the source editor
            waitForRepo(a.uppercase())
            leaveMarket(route)
        } finally {
            // Release a blocked ordinary fixture IO callback before the inner Compose rule unwinds.
            release.countDown()
        }
    }

    @Test fun lateCatalogAndSourceEditCannotReplaceNewerSelection() {
        val dir=fixtureFiles.newFolder("market-edit-selection")
        val bytes=fixtureIndex()
        val loadStarted=CountDownLatch(1);val loadRelease=CountDownLatch(1)
        val editStarted=CountDownLatch(1);val editRelease=CountDownLatch(1)
        val writes=AtomicInteger()
        val store=Marketplace(dir){repo->
            if(repo==a){loadStarted.countDown();check(loadRelease.await(15,TimeUnit.SECONDS))}
            indexFor(bytes,repo)
        }
        store.saveSources(listOf(a,b))
        try {
            val route=showMarket(store,a) {market,action ->
                editStarted.countDown();check(editRelease.await(15,TimeUnit.SECONDS))
                market.editSource(action).also{writes.incrementAndGet()}
            }
            assertTrue(loadStarted.await(8,TimeUnit.SECONDS))
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("market-source:$b").performScrollTo().performClick()
            waitForRepo(b)
            loadRelease.countDown()
            waitForCache(dir,a,indexFor(bytes,a))
            ui.waitForIdle()
            ui.onNodeWithText("Source $a",substring=true).assertDoesNotExist()
            ui.onNodeWithTag("sources").performClick()
            ui.onNodeWithTag("market-remove:$a").performScrollTo().performClick()
            assertTrue(editStarted.await(8,TimeUnit.SECONDS))
            ui.onNodeWithTag("market-source:$default").performScrollTo().performClick()
            waitForRepo(default)
            editRelease.countDown()
            ui.waitUntil(8000){writes.get()==1}
            waitForRepo(default)
            assertEquals(listOf(default,b),store.sources())
            ui.onNodeWithText("Source $b",substring=true).assertDoesNotExist()
            // The edit callback writes before the Compose state publishes the updated sources.
            ui.onNodeWithTag("sources").performClick()
            ui.waitUntil(8000){
                ui.onAllNodesWithTag("market-source:$default").fetchSemanticsNodes().isNotEmpty() &&
                    ui.onAllNodesWithTag("market-source:$b").fetchSemanticsNodes().isNotEmpty() &&
                    ui.onAllNodesWithTag("market-source:$a").fetchSemanticsNodes().isEmpty()
            }
            ui.onNodeWithTag("market-source:$a").assertDoesNotExist()
            back()
            waitForRepo(default)
            leaveMarket(route)
        } finally {
            loadRelease.countDown()
            editRelease.countDown()
        }
    }

    @Test fun failedSourceEditPreservesInputAndCanRetryWithoutReentry() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=fixtureFiles.newFolder("market-edit-failure")
        val bytes=fixtureIndex()
        val store=Marketplace(dir){indexFor(bytes,it)}
        val tries=AtomicInteger()
        val route=showMarket(store,default) {market,action ->
            if(tries.incrementAndGet()==1) throw java.io.IOException("fixture source write unavailable")
            market.editSource(action)
        }
        waitForRepo(default)
        ui.onNodeWithTag("sources").performClick()
        ui.onNodeWithTag("source-address").performScrollTo().performTextInput(a)
        ui.onNodeWithTag("source-add").performScrollTo().performClick()
        ui.waitUntil(8000){tries.get()==1}
        // The invocation counter advances before the exception reaches MarketPage.
        // Observe the real error UI before retrying the existing input.
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        val errorText=app.getString(R.string.market_error)
        ui.waitUntil(8000){ui.onAllNodesWithText(errorText).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText(errorText).assertIsDisplayed()
        ui.waitForIdle()
        assertEquals(listOf(default),store.sources())
        // The input is still present. Retrying without re-entering text must install the intended source.
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        ui.onNodeWithTag("source-address").assertExists()
        ui.onNodeWithTag("source-address").assertTextContains(a)
        ui.onNodeWithTag("source-add").performScrollTo().performClick()
        waitForRepo(a)
        assertEquals(listOf(default,a),store.sources())
        assertEquals(2,tries.get())
        leaveMarket(route)
    }
}
