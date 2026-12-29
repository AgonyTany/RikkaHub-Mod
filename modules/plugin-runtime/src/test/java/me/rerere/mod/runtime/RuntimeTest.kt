package me.rerere.mod.runtime

import kotlinx.coroutines.*
import me.rerere.mod.plugins.*
import org.junit.Assert.*
import org.junit.Test

class RuntimeTest {
    private val manifest = """{"id":"demo","name":"Demo","api":1,"version":"1.0.0","category":"TOOL","contributions":[{"key":"test","kind":"CHAT_TOOL","invocation":"LOAD"}],"permissions":["script.run","network","hook.install"]}"""
    private val spec = PluginManifest.parse(manifest)
    private val registry = PluginRegistry()
    private val store = object : PolicyStore {
        var data: String? = null
        override fun load() = data
        override fun save(value: String) { data = value }
    }
    private val policy = PermissionEngine(store)
    private val runtime = ScriptRuntime(registry,policy,QuickEngine)
    private val who = runtime.install(manifest,mapOf("test" to "x => x + 1"))
    private fun entry() = registry.catalog().entries.single()
    private fun decide(key: String) = policy.decide(who,spec,key)

    @Test fun closedByDefault() {
        assertEquals(Choice.ALLOW,decide("script.run"))
        assertEquals(Choice.ASK,decide("network"))
        assertEquals(Choice.DENY,decide("hook.install"))
        assertEquals(Choice.DENY,decide("shell"))
        assertEquals(Choice.DENY,decide("unknown"))
    }
    @Test fun overridesAndReload() {
        val r = Rule(Mode.DEVELOPER,mapOf("network" to Choice.DENY, "hook.install" to Choice.ALLOW))
        policy.replace(Policy(defaults=mapOf("network" to Choice.ALLOW),plugins=mapOf(who.key to r)))
        assertEquals(Choice.DENY,decide("network"))
        assertEquals(Choice.ALLOW,PermissionEngine(store).decide(who,spec,"hook.install"))
        assertEquals(Choice.DENY,policy.decide(who,spec,"shell"))
        policy.replace(Policy(Mode.DEVELOPER,plugins=mapOf(who.key to Rule(Mode.STANDARD))))
        assertEquals(Choice.DENY,decide("hook.install"))
    }
    @Test fun codeChangeDoesNotInheritPrivateGrant() {
        policy.replace(Policy(plugins=mapOf(who.key to Rule(choices=mapOf("network" to Choice.ALLOW)))))
        registry.uninstall("demo")
        val other=runtime.install(manifest,mapOf("test" to "x => x"))
        assertNotEquals(who,other)
        assertEquals(Choice.ASK,policy.decide(other,spec,"network"))
    }
    @Test fun disposableVms() = runBlocking {
        assertEquals(Outcome.Success("3"),QuickEngine.run("x=>{globalThis.old=1;return x+1}","2",2000))
        val js="x=>[typeof old,typeof fetch,typeof require,typeof process,typeof document].join(',')"
        assertEquals(Outcome.Success("\"undefined,undefined,undefined,undefined,undefined\""),QuickEngine.run(js,"null",2000))
    }
    @Test(timeout=20000) fun timeoutAndRecovery() = runBlocking {
        for (source in listOf("x=>{while(true){}}","x=>({toJSON(){while(true){}}})")) {
            assertEquals(failure(Fault.TIMEOUT),QuickEngine.run(source,"{}",150))
        }
        assertEquals(Outcome.Success("42"),QuickEngine.run("x=>42","null",2000))
    }
    @Test fun noSecretsInErrorsAndBoundedResults() = runBlocking {
        assertEquals(failure(Fault.SCRIPT),QuickEngine.run("x=>{throw Error('sensitive')}","{}",2000))
        assertEquals(failure(Fault.TOO_LARGE),QuickEngine.run("x=>'a'.repeat(60000)","{}",2000))
        assertEquals(failure(Fault.TOO_LARGE),QuickEngine.run("x=>x"," ".repeat(MAX_INPUT+1),2000))
    }
    @Test fun oneTimeGrantAndRevocation() = runBlocking {
        registry.enable("demo")
        policy.replace(Policy(defaults=mapOf("script.run" to Choice.ASK)))
        assertEquals(Outcome.Success("2"),runtime.invoke(entry(),"1") { _,_->true })
        assertEquals(failure(Fault.DENIED),runtime.invoke(entry(),"1"))
        assertEquals(failure(Fault.DENIED),runtime.invoke(entry(),"1") { _,_->policy.replace(Policy());true })
        val stale=entry();registry.disableAll();registry.enable("demo")
        assertEquals(failure(Fault.INACTIVE),runtime.invoke(stale,"1"))
    }
    @Test fun failureBreakerResetsOnReenable() = runBlocking {
        registry.enable("demo")
        repeat(3) { assertEquals(failure(Fault.SCRIPT),runtime.invoke(entry(),"bad")) }
        assertEquals(failure(Fault.SUSPENDED),runtime.invoke(entry(),"1"))
        registry.disableAll();registry.enable("demo")
        assertEquals(Outcome.Success("2"),runtime.invoke(entry(),"1"))
    }
    @Test(timeout=10000) fun cancellationAndExclusion() = runBlocking {
        val ready=CompletableDeferred<Unit>();val ended=CompletableDeferred<Unit>()
        val r=PluginRegistry()
        val rt=ScriptRuntime(r,policy,Engine { _,_,_->
            ready.complete(Unit);try { awaitCancellation() } finally { ended.complete(Unit) }
        })
        rt.install(manifest,mapOf("test" to "x=>x"));r.enable("demo")
        val item=r.catalog().entries.single()
        val work=async { rt.invoke(item,"1") };ready.await()
        assertEquals(failure(Fault.BUSY),rt.invoke(item,"1"));r.disableAll();ended.await()
        assertEquals(failure(Fault.INACTIVE),work.await())
    }
}
