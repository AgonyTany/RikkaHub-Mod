package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

class TaskDispatchTest {
    @Test fun directSelectedOnly() = runBlocking {
        val runtime=PluginHost.scripts(InstrumentationRegistry.getInstrumentation().targetContext)
        val before=runtime.permissions.snapshot()
        val id=runtime.install("""{"id":"direct","name":"Direct","api":1,"version":"1.0.0","category":"TOOL","permissions":["script.run","chat.current"],"contributions":[{"key":"test","kind":"CHAT_TOOL","invocation":"DIRECT"}]}""",mapOf("test" to "x=>x.input.toUpperCase()"))
        try {
            PluginHost.registry.enable("direct")
            val task=TurnDispatch.resolve(TurnTags(setOf("demo"),setOf("direct"),"hello"),UsageMode.MANUAL,UsageMode.MANUAL,emptySet(),emptySet())
            val plan=PluginHost.plan(CallScope("a","c",null),enabledOwners=task.plugins)
            assertTrue(runCatching { task.prepare(plan,true){"instructions"} }.isFailure)
            runtime.permissions.replace(Policy(plugins=mapOf(id.key to Rule(choices=mapOf("chat.current" to Choice.ALLOW)))))
            val body=task.prepare(plan,true){"instructions"}.attach(emptyList()).single().summaryAsText()
            assertTrue(body.contains("HELLO"));assertTrue(body.contains("instructions"))
        } finally { PluginHost.registry.uninstall("direct");runtime.permissions.replace(before) }
    }
}
