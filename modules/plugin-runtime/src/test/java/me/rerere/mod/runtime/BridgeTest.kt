package me.rerere.mod.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import me.rerere.mod.plugins.*

class BridgeTest {
    private val scope=CallScope("a","conversation",null)
    private val a=Registration("a",Contribution("before",Kind.HOOK,hook=HookPoint.USER_TEXT),1)
    private val b=Registration("b",Contribution("before",Kind.HOOK,priority=3,hook=HookPoint.USER_TEXT),2)
    @Test fun orderAndScope() = runBlocking {
        val list=mutableListOf<String>()
        val p=ExtensionPlan(Catalog(emptyList(),listOf(a,b,b)),scope,setOf(a.id,b.id)) { item,json ->
            list.add(item.id);Outcome.Success(json.dropLast(1)+item.owner+"\"")
        }
        assertEquals("hi",p.transform(HookPoint.ASSISTANT_TEXT,"hi"))
        assertEquals("hiba",p.transform(HookPoint.USER_TEXT,"hi"))
        assertEquals(listOf(b.id,a.id),list)
        assertEquals(Outcome.Failure(Fault.DENIED),p.run(a.copy(generation=2),"null"))
    }
    @Test fun invalidHookKeepsText() = runBlocking {
        val p=ExtensionPlan(Catalog(emptyList(),listOf(a,b)),scope,setOf(a.id,b.id)) { item,_ ->
            if(item == a) error("plugin crash") else Outcome.Success("null")
        }
        assertEquals("keep",p.transform(HookPoint.USER_TEXT,"keep"))
    }
    @Test fun denyUnboundOrUndeclaredAndStale() = runBlocking {
        val registry=PluginRegistry()
        val policy=PermissionEngine(object: PolicyStore { override fun load():String?=null;override fun save(value:String) {} })
        val rt=ScriptRuntime(registry,policy,QuickEngine)
        val json="""{"id":"demo","api":1,"name":"Demo","version":"1.0.0","category":"TOOL","contributions":[{"key":"go","kind":"CHAT_TOOL","invocation":"LOAD"}],"permissions":["script.run","tools.invoke"]}"""
        rt.install(json,mapOf("go" to "x=>x"));registry.enable("demo")
        val entry=registry.catalog().entries.single()
        val bridge=NativeBridge(rt,scope,mapOf(Port.SKILL to NativeAdapter { Outcome.Success(it.scope.conversation).json },Port.NETWORK to NativeAdapter { error("blocked") })) { _,_-> true }
        assertEquals(Outcome.Success("conversation"),bridge.dispatch(entry,Port.SKILL,"{}"))
        assertEquals(Outcome.Failure(Fault.DENIED),bridge.dispatch(entry,Port.NETWORK,"{}"))
        assertEquals(Outcome.Failure(Fault.DENIED),bridge.dispatch(entry,Port.STORAGE,"{}"))
        registry.disableAll();assertEquals(Outcome.Failure(Fault.INACTIVE),bridge.dispatch(entry,Port.SKILL,"{}"))
    }
}
