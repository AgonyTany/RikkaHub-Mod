package me.rerere.mod.runtime

import kotlinx.coroutines.*
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.plugins.Registration
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** All adapters below are admitted, in-memory waits or literal text. No engine,
 * native service, filesystem, network call, or new invocation after disable. */
class NativeLifetimeTest {
    private class MemoryStore : PolicyStore {
        private var text: String? = null
        var failWrite = false
        override fun load() = text
        override fun initialize(value: String) = save(value)
        override fun save(value: String) {
            check(!failWrite) { "Local fixture persistence failed" }
            text = value
        }
    }
    private class Fixture {
        val registry = PluginRegistry()
        val store = MemoryStore()
        val permissions = PermissionEngine(store)
        val runtime = ScriptRuntime(registry, permissions, Engine { _, _, _ -> error("No script execution in this fixture") })
        private val scope = CallScope("ordinary", "fixture", null)
        init { permissions.replace(Policy(defaults = mapOf(Access.TOOLS.key to Choice.ALLOW))) }
        fun register(id: String): Registration {
            val manifest = """{"id":"$id","api":1,"name":"Ordinary fixture","version":"1.0.0","category":"TOOL","contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}],"permissions":["script.run","tools.invoke"]}"""
            runtime.install(manifest, mapOf("main" to "x=>x"))
            registry.enable(id)
            return registry.catalog().chatTools().single { it.owner == id }
        }
        fun bridge(adapter: NativeAdapter) = NativeBridge(runtime, scope, mapOf(Port.SKILL to adapter)) { _, _ ->
            error("Declared positive fixture needs no additional approval")
        }
        fun close() { registry.disableAll() }
    }
    private class InertWait(
        holdCleanup: Boolean = false,
        private val duringManagement: AtomicBoolean? = null,
        private val managementThread: Thread? = null,
    ) {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cleanupEntered = CompletableDeferred<Unit>()
        val cleanupRelease = CompletableDeferred<Unit>().also { if (!holdCleanup) it.complete(Unit) }
        val cleaned = CompletableDeferred<Unit>()
        val inlineCleanup = AtomicBoolean(false)
        suspend fun run(call: NativeCall): String {
            assertTrue("Ordinary fixture admitted with current receipt", call.valid())
            entered.complete(Unit)
            try {
                release.await()
                return "\"ordinary\""
            } finally {
                if (duringManagement?.get() == true && Thread.currentThread() === managementThread) inlineCleanup.set(true)
                cleanupEntered.complete(Unit)
                withContext(NonCancellable) { cleanupRelease.await(); cleaned.complete(Unit) }
            }
        }
        fun finish() { release.complete(Unit); cleanupRelease.complete(Unit) }
    }
    private val body = """{"args":{"name":"ordinary-fixture"}}"""
    private suspend fun entered(wait: InertWait) = withTimeout(2_000) { wait.entered.await() }
    private suspend fun cleanupStarted(wait: InertWait) = withTimeoutOrNull(2_000) { wait.cleanupEntered.await(); true } ?: false

    @Test fun ownerDisposeCancelsOnlyItsAdmittedWaitAndDrainsOffManagementThread() = runBlocking {
        val fixture = Fixture()
        val a = fixture.register("ordinary_a")
        val b = fixture.register("ordinary_b")
        val duringManagement = AtomicBoolean(false)
        val thread = Thread.currentThread()
        val aWait = InertWait(true, duringManagement, thread)
        val bWait = InertWait()
        val aBridge = fixture.bridge(NativeAdapter { aWait.run(it) })
        val bBridge = fixture.bridge(NativeAdapter { bWait.run(it) })
        val aJob = async(Dispatchers.Unconfined) { aBridge.dispatch(a, Port.SKILL, body) }
        val bJob = async(Dispatchers.Unconfined) { bBridge.dispatch(b, Port.SKILL, body) }
        try {
            entered(aWait); entered(bWait)
            // Ordinary metadata lifecycle change; only pure previously admitted waits exist.
            synchronized(Any()) {
                duringManagement.set(true)
                try { fixture.registry.disable(a.owner) } finally { duringManagement.set(false) }
            }
            assertTrue("Ended owner's inert wait must begin cleanup", cleanupStarted(aWait))
            assertFalse("Management transaction must not run adapter cleanup inline", aWait.inlineCleanup.get())
            assertFalse("Caller cannot finish before its bounded fake cleanup drains", aJob.isCompleted)
            assertFalse("Unrelated application's admitted wait stays active", bJob.isCompleted)
            bWait.finish()
            assertEquals(Outcome.Success("\"ordinary\""), withTimeout(2_000) { bJob.await() })
            aWait.cleanupRelease.complete(Unit)
            assertEquals(Outcome.Failure(Fault.INACTIVE), withTimeout(2_000) { aJob.await() })
            assertTrue(aWait.cleaned.isCompleted)
            // A normal, explicitly re-enabled generation can complete a fresh local fixture.
            fixture.registry.enable(a.owner)
            val fresh = fixture.registry.catalog().chatTools().single { it.owner == a.owner }
            assertNotEquals(a.generation, fresh.generation)
            assertEquals(Outcome.Success("\"fresh\""), fixture.bridge(NativeAdapter { "\"fresh\"" }).dispatch(fresh, Port.SKILL, body))
        } finally {
            aWait.finish(); bWait.finish()
            withContext(NonCancellable) { aJob.cancelAndJoin(); bJob.cancelAndJoin() }
            fixture.close()
        }
    }

    @Test fun successfulMetadataRevisionEndsAdmittedWaitButFailedPersistenceDoesNot() = runBlocking {
        val fixture = Fixture()
        val entry = fixture.register("ordinary_epoch")
        val first = InertWait()
        val firstJob = async { fixture.bridge(NativeAdapter { first.run(it) }).dispatch(entry, Port.SKILL, body) }
        try {
            entered(first)
            val revision = fixture.permissions.revision()
            fixture.store.failWrite = true
            val failed = runCatching { fixture.permissions.replace(fixture.permissions.snapshot()) }.exceptionOrNull()
            assertTrue(failed is IllegalStateException)
            assertEquals(revision, fixture.permissions.revision())
            fixture.store.failWrite = false
            first.finish()
            assertEquals(Outcome.Success("\"ordinary\""), withTimeout(2_000) { firstJob.await() })
            val next = InertWait(true)
            val nextJob = async { fixture.bridge(NativeAdapter { next.run(it) }).dispatch(entry, Port.SKILL, body) }
            try {
                entered(next)
                // Commit identical ordinary policy metadata, with no capability change.
                fixture.permissions.replace(fixture.permissions.snapshot())
                assertEquals(revision + 1, fixture.permissions.revision())
                assertTrue("Prior-revision inert wait must begin cleanup", cleanupStarted(next))
                assertFalse(nextJob.isCompleted)
                next.cleanupRelease.complete(Unit)
                assertEquals(Outcome.Failure(Fault.INACTIVE), withTimeout(2_000) { nextJob.await() })
                assertTrue(next.cleaned.isCompleted)
                assertEquals(Outcome.Success("\"current\""), fixture.bridge(NativeAdapter { "\"current\"" }).dispatch(entry, Port.SKILL, body))
            } finally { next.finish(); withContext(NonCancellable) { nextJob.cancelAndJoin() } }
        } finally {
            fixture.store.failWrite = false; first.finish()
            withContext(NonCancellable) { firstJob.cancelAndJoin() }; fixture.close()
        }
    }

    @Test fun callerAndLocalAdapterCancellationStayDistinctAndOriginalContextSurvives() = runBlocking {
        val fixture = Fixture()
        val entry = fixture.register("ordinary_caller")
        val wait = InertWait()
        val invocation = AtomicInteger()
        val own = CancellationException("ordinary adapter canceled")
        val bridge = fixture.bridge(NativeAdapter { call ->
            when (invocation.incrementAndGet()) {
                1 -> wait.run(call)
                2 -> throw own
                else -> {
                    assertEquals("ordinary-caller-context", currentCoroutineContext()[CoroutineName]?.name)
                    "\"ordinary\""
                }
            }
        })
        val caller = launch { bridge.dispatch(entry, Port.SKILL, body) }
        try {
            entered(wait)
            withTimeout(2_000) { caller.cancelAndJoin() }
            assertTrue(caller.isCancelled); assertTrue(wait.cleaned.isCompleted)
            val error = runCatching { bridge.dispatch(entry, Port.SKILL, body) }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertEquals(own.message, error?.message)
            assertTrue(generateSequence(error) { it.cause }.any { it === own })
            // Same bridge/key: cancellation and drainage have released its normal execution slot.
            val result = withContext(CoroutineName("ordinary-caller-context")) { bridge.dispatch(entry, Port.SKILL, body) }
            assertEquals(Outcome.Success("\"ordinary\""), result)
        } finally { wait.finish(); withContext(NonCancellable) { caller.cancelAndJoin() }; fixture.close() }
    }

    @Test fun ordinaryTimeoutAndWorkerFailureRetainTheirOriginalCategories() = runBlocking {
        val fixture = Fixture()
        val entry = fixture.register("ordinary_timeout")
        val invocation = AtomicInteger()
        val cleaned = CompletableDeferred<Unit>()
        val bridge = fixture.bridge(NativeAdapter {
            when (invocation.incrementAndGet()) {
                1 -> error("ordinary local worker fixture")
                2 -> try { awaitCancellation() } finally { cleaned.complete(Unit) }
                else -> "\"ordinary\""
            }
        })
        try {
            assertEquals(Outcome.Failure(Fault.WORKER), bridge.dispatch(entry, Port.SKILL, body))
            // Existing native 15-second deadline; entirely inert wait, no external operation.
            assertEquals(Outcome.Failure(Fault.TIMEOUT), withTimeout(20_000) { bridge.dispatch(entry, Port.SKILL, body) })
            assertTrue(cleaned.isCompleted)
            assertEquals(Outcome.Success("\"ordinary\""), bridge.dispatch(entry, Port.SKILL, body))
        } finally { fixture.close() }
    }
}
