package me.rerere.mod.runtime

import kotlinx.coroutines.*
import me.rerere.mod.plugins.PluginManifest
import me.rerere.mod.plugins.PluginRegistry
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RuntimeLifecyclePolicyTest {
    private val manifest = """{"id":"lifecycle-fixture","name":"Lifecycle fixture","api":1,"version":"1.0.0","category":"TOOL","contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}],"permissions":["script.run"]}"""
    private val spec = PluginManifest.parse(manifest)
    private val who = Identity(spec.id,"b".repeat(64))
    private class MemoryStore(var data:String?=null):PolicyStore {
        override fun load()=data
        override fun save(value:String) { data=value }
    }

    @Test(timeout=10000) fun cancellationRetainsSlotUntilExecutionHasFinished()=runBlocking {
        val started=CompletableDeferred<Unit>()
        val draining=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val registry=PluginRegistry()
        var invocations=0
        val runtime=ScriptRuntime(registry,PermissionEngine(MemoryStore()),Engine { _,_,_->
            if(++invocations==1) {
                started.complete(Unit)
                try { awaitCancellation() }
                finally { withContext(NonCancellable) { draining.complete(Unit);release.await() } }
            } else Outcome.Success("2")
        })
        runtime.install(manifest,mapOf("main" to "x=>x"));registry.enable(spec.id)
        val item=registry.catalog().entries.single()
        val work=async { runtime.invoke(item,"1") }
        try {
            started.await();work.cancel();draining.await()
            assertEquals(Outcome.Failure(Fault.BUSY),runtime.invoke(item,"2"))
            assertEquals(1,invocations)
        } finally { release.complete(Unit);work.join() }
        assertEquals(Outcome.Success("2"),runtime.invoke(item,"2"))
        registry.disableAll()
    }

    @Test fun ambiguousEmptyPolicyAfterExplicitDenialRemainsDenied() {
        val store=MemoryStore()
        PermissionEngine(store).replace(Policy(plugins=mapOf(who.key to Rule(choices=mapOf(Access.RUN.key to Choice.DENY)))))
        store.data="{}"
        assertEquals(Choice.DENY,PermissionEngine(store).decide(who,spec,Access.RUN.key))
    }

    @Test fun corruptPolicyLeavesPermissionEngineAvailableAndClosed() {
        val restored=PermissionEngine(MemoryStore("{"))
        assertFalse(restored.isHealthy())
        assertEquals(Choice.DENY,restored.decide(who,spec,Access.RUN.key))
        restored.recover()
        assertTrue(restored.isHealthy())
        assertEquals(Choice.ASK,restored.decide(who,spec,Access.RUN.key))
    }

    @Test fun damagedPolicyStructureRequiresExplicitRecovery() {
        // Ordinary saved settings can be incomplete, merged twice, or have a wrong
        // value type after an interrupted migration. None should restore defaults.
        val incomplete=listOf(
            """{"schema":1}""",
            """{"mode":"STANDARD"}""",
            """{"defaults":{}}""",
            """{"plugins":{}}""",
            """{"schema":1,"mode":"STANDARD","defaults":{"script.run":"DENY"}}""",
            """{"schema":"1","mode":"STANDARD","defaults":{},"plugins":{}}""",
            """{"defaults":{"unknown.preference":"DENY"}}""",
            """{"plugins":{"lifecycle-fixture":{"choices":{"script.run":"DENY"}}}}""",
            """{"defaults":{"script.run":"DENY"},"defaults":{"script.run":"DENY"}}"""
        )
        for (saved in incomplete) {
            val engine=PermissionEngine(MemoryStore(saved))
            assertFalse("Damaged settings must require recovery: $saved",engine.isHealthy())
            assertEquals(Choice.DENY,engine.decide(who,spec,Access.RUN.key))
        }
    }

    @Test fun genuineSparseLegacyPolicyAndNewCompleteDefaultsRoundTrip() {
        val sparse=listOf(
            Policy(mode=Mode.DEVELOPER),
            Policy(defaults=mapOf(Access.RUN.key to Choice.DENY)),
            Policy(plugins=mapOf(who.key to Rule(choices=mapOf(Access.RUN.key to Choice.DENY)))),
            Policy(plugins=mapOf(who.key to Rule()))
        )
        for (policy in sparse) {
            val saved=Json.encodeToString(Policy.serializer(),policy)
            val restored=PermissionEngine(MemoryStore(saved))
            assertTrue(restored.isHealthy())
            assertEquals(policy,restored.snapshot())
        }
        val store=MemoryStore()
        val engine=PermissionEngine(store)
        assertTrue(engine.isHealthy())
        engine.replace(Policy())
        assertEquals(Policy(),PermissionEngine(store).snapshot())
        assertTrue(PermissionEngine(store).isHealthy())
    }
}
