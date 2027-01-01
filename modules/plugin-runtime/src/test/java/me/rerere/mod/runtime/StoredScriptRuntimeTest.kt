package me.rerere.mod.runtime

import kotlinx.coroutines.*
import me.rerere.mod.plugins.PluginRegistry
import org.junit.Assert.*
import org.junit.Test

class StoredScriptRuntimeTest {
    private class MemoryStore:PolicyStore {
        private var policy:String?=null
        override fun load()=policy
        override fun save(value:String) {policy=value}
    }
    private fun source(id:String)=ScriptSource(
        """{"id":"$id","name":"$id","api":1,"version":"1.0.0","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""",
        mapOf("main" to "x=>x"),mapOf("notes.txt" to "ordinary resource"))
    private fun runtime(reg:PluginRegistry,engine:Engine=Engine { script,input,_->
        check(script=="x=>x");Outcome.Success(input)
    })=ScriptRuntime(reg,PermissionEngine(MemoryStore()),engine)

    @Test fun storedDefinitionReloadsOnlyForNewActiveGeneration()=runBlocking<Unit> {
        val reg=PluginRegistry();val rt=runtime(reg)
        val original=source("cold")
        val legacyReg=PluginRegistry();val legacy=runtime(legacyReg).install(original.manifestJson,original.scripts,original.assets)
        var reads=0
        val actor=rt.installStored(original) {reads++;original}
        assertEquals(legacy,actor)
        assertEquals(0,reads)
        reg.enable("cold")
        val current=reg.catalog().entries.single()
        assertEquals(actor,rt.identity(current));assertEquals(1,reads)
        assertEquals(Outcome.Success("1"),rt.invoke(current,"1"))
        reg.enable("cold");assertEquals(1,reads)
        reg.disable("cold");assertNull(rt.identity(current));assertEquals(1,reads)
        reg.enable("cold");assertEquals(2,reads)
        val next=reg.catalog().entries.single()
        assertNotEquals(current,next);assertEquals(actor,rt.identity(next))
        assertEquals(Outcome.Failure(Fault.INACTIVE),rt.invoke(current,"1"))
        assertEquals(Outcome.Success("2"),rt.invoke(next,"2"));assertEquals(2,reads)
        reg.disableAll()
    }

    @Test fun ordinaryReloadFailureLeavesUnrelatedGenerationAndCanRetry()=runBlocking<Unit> {
        val reg=PluginRegistry();val rt=runtime(reg)
        val stable=source("stable");val moving=source("moving")
        rt.installStored(stable) {stable};reg.enable("stable")
        val existing=reg.catalog().entries.single()
        var current=moving
        val who=rt.installStored(moving) {current}
        current=moving.copy(assets=mapOf("notes.txt" to "different stored resource"))
        assertThrows(IllegalStateException::class.java) {reg.enable("moving")}
        assertEquals(existing,reg.catalog().entries.single())
        assertEquals(Outcome.Success("3"),rt.invoke(existing,"3"))
        current=moving
        reg.enable("moving")
        val ready=reg.catalog().entries.single {it.owner=="moving"}
        assertEquals(who,rt.identity(ready));assertEquals(Outcome.Success("4"),rt.invoke(ready,"4"))
        assertEquals(existing,reg.catalog().entries.single {it.owner=="stable"})
        reg.disableAll()
    }

    @Test(timeout=10000) fun ordinaryDisablePreservesUnrelatedWorkAndDrainsOwnSession()=runBlocking<Unit> {
        val reg=PluginRegistry()
        val firstStarted=CompletableDeferred<Unit>();val firstFinish=CompletableDeferred<Unit>()
        val secondStarted=CompletableDeferred<Unit>();val draining=CompletableDeferred<Unit>();val drainDone=CompletableDeferred<Unit>()
        val rt=runtime(reg,Engine { script,input,_->
            check(script=="x=>x")
            when(input) {
                "1" -> {firstStarted.complete(Unit);firstFinish.await();Outcome.Success(input)}
                "2" -> {secondStarted.complete(Unit);try {awaitCancellation()} finally {withContext(NonCancellable) {draining.complete(Unit);drainDone.await()}} }
                else -> Outcome.Success(input)
            }
        })
        val a=source("running");val b=source("neighbor")
        var loads=0
        rt.installStored(a) {loads++;a};rt.installStored(b) {b};reg.enableAll(setOf("running","neighbor"))
        val prior=reg.catalog().entries.single {it.owner=="running"}
        val first=async {rt.invoke(prior,"1")}
        try {
            firstStarted.await();reg.disable("neighbor")
            assertEquals(prior,reg.catalog().entries.single())
            assertEquals(1,loads);firstFinish.complete(Unit)
            assertEquals(Outcome.Success("1"),first.await())
        } finally {firstFinish.complete(Unit);first.cancelAndJoin()}
        val second=async {rt.invoke(prior,"2")}
        try {
            secondStarted.await();reg.disable("running");draining.await()
            reg.enable("running");assertEquals(2,loads)
            val next=reg.catalog().entries.single()
            assertNotEquals(prior,next)
            assertEquals(Outcome.Failure(Fault.BUSY),rt.invoke(next,"3"))
            drainDone.complete(Unit)
            assertEquals(Outcome.Failure(Fault.INACTIVE),second.await())
            assertEquals(Outcome.Success("3"),rt.invoke(next,"3"))
        } finally {drainDone.complete(Unit);second.cancelAndJoin();reg.disableAll()}
    }
}
