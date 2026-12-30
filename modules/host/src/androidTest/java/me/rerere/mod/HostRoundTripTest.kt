package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

class HostRoundTripTest {
    @Test fun pluginRoundTrip() = runBlocking {
        val rt = PluginHost.scripts(InstrumentationRegistry.getInstrumentation().targetContext)
        val json = """{"id":"fixture","name":"Fixture","version":"1.0.0","api":1,"category":"TOOL",
            "permissions":["script.run","tools.invoke","hook.install","chat.current","request.modify"],
            "contributions":[{"key":"call","kind":"CHAT_TOOL","invocation":"LOAD"},
            {"key":"before","kind":"HOOK","hook":"USER_TEXT"}]}"""
        val previous = rt.permissions.snapshot()
        val subject = rt.install(json,mapOf("before" to "x=>x.toUpperCase()",
            "call" to "x=>({nativeCall:{port:'SKILL',name:'use_skill',args:{name:x.input}}})"))
        try {
            PluginHost.registry.enable("fixture")
            val scope = CallScope("demo","fixture",null)
            val enabled=checkNotNull(PluginHost.plan(scope,enabledOwners=setOf("fixture")))
            assertEquals(1,enabled.tools(emptySet()).size)
            val other=checkNotNull(PluginHost.plan(scope.copy(assistant="other")))
            assertTrue(other.tools(emptySet()).isEmpty())
            val automatic = checkNotNull(PluginHost.plan(scope))
            assertTrue(automatic.tools(emptySet()).isEmpty())
            assertEquals("test",automatic.transform(HookPoint.USER_TEXT,"test"))
            val grants = listOf("tools.invoke","hook.install","chat.current","request.modify").associateWith { Choice.ALLOW }
            rt.permissions.replace(Policy(plugins=mapOf(subject.key to Rule(Mode.DEVELOPER,grants))))
            val plan = checkNotNull(PluginHost.plan(scope,setOf("fixture:call")))
            assertEquals("TEST",plan.transform(HookPoint.USER_TEXT,"test"))
            val skill = Tool(name="use_skill",description="test adapter",execute={ args ->
                listOf(UIMessagePart.Text("local:"+args.jsonObject.getValue("name").jsonPrimitive.content))
            })
            val tool = ChatExtensions.appendTools(plan,listOf(skill)).last()
            val args=buildJsonObject { put("input","fixture") }
            assertTrue(tool.needsApproval(args))
            assertEquals("local:fixture",(tool.execute(args).single() as UIMessagePart.Text).text)
            PluginHost.registry.disableAll()
            assertEquals(Outcome.Failure(Fault.INACTIVE),plan.run(plan.entries(Kind.CHAT_TOOL).single(),"{}"))
        } finally {
            PluginHost.registry.uninstall("fixture")
            rt.permissions.replace(previous)
        }
    }
}
