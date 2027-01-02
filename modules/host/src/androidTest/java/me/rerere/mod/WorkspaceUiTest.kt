package me.rerere.mod

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.runtime.*
import org.junit.Test
import org.junit.Assert.*

class WorkspaceUiTest {
    @get:org.junit.Rule val ui=createComposeRule()
    @Test fun workspaceApprovalAndRevocation() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val rt=PluginHost.scripts(app)
        val saved=rt.permissions.snapshot()
        val who=rt.install("""{"id":"route-test","name":"Route","version":"1.0.0","category":"TOOL","api":1,"permissions":["script.run","tools.invoke","files.write"],"contributions":[{"kind":"CHAT_TOOL","key":"write","invocation":"LOAD"}]}""", mapOf("write" to "x=>({nativeCall:{port:'FILE_WRITE',name:'workspace_write_file',args:{path:'test.txt',text:x.input}}})"))
        val work=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val writes=AtomicInteger()
        val ready=java.util.concurrent.atomic.AtomicBoolean(true)
        try {
            ui.setContent { MaterialTheme { PluginApprovalHost() } };ui.waitForIdle()
            rt.permissions.replace(Policy(plugins=mapOf(who.key to Rule(choices=mapOf("files.write" to Choice.ALLOW,"tools.invoke" to Choice.ALLOW)))))
            PluginHost.registry.enable(who.id)
            val route=WorkspaceRoute("test","SSH#12345678","/home/test",true) { ready.get() }
            val scope=CallScope("test","one",route.id)
            val plan=checkNotNull(PluginHost.plan(scope,enabledOwners=setOf(who.id)))
            val writer=Tool(name="workspace_write_file",description="fixture",execute={ args ->
                assertEquals(route.label,args.jsonObject.getValue("workspace").jsonPrimitive.content)
                assertFalse(args.jsonObject.getValue("overwrite").jsonPrimitive.boolean)
                assertEquals("/home/test/test.txt",args.jsonObject.getValue("path").jsonPrimitive.content)
                writes.incrementAndGet();listOf(UIMessagePart.Text("ok"))
            })
            val tool=ChatExtensions.appendTools(plan,listOf(writer),route=route).last()
            fun startApproval(): Deferred<Boolean> {
                val task=work.async { runCatching { tool.execute(buildJsonObject { put("input","example") }) }.isSuccess }
                ui.waitUntil(12000) { PluginApprovals.open.value?.operation!=null }
                assertTrue(PluginApprovals.open.value!!.operation!!.contains(route.label))
                return task
            }
            fun finish(task:Deferred<Boolean>) = runBlocking { withTimeout(5000L) { task.await() } }
            fun execute(accept:Boolean, before:()->Unit={}) : Boolean {
                val task=startApproval()
                before()
                ui.onNodeWithText(app.getString(if(accept) R.string.mod_once else R.string.mod_cancel)).performClick()
                return finish(task)
            }
            assertFalse(execute(false));assertEquals(0,writes.get())
            assertTrue(execute(true));assertEquals(1,writes.get())
            assertFalse(execute(true){ ready.set(false) });ready.set(true)
            // An already displayed approval belongs to the current plugin lifetime.
            // Disabling the owner must terminate it without requiring a stale click.
            val pending=startApproval()
            val question=checkNotNull(PluginApprovals.open.value)
            ui.onNodeWithText(app.getString(R.string.mod_once)).assertIsDisplayed()
            assertFalse(question.answer.isCompleted)
            PluginHost.registry.disable(who.id)
            assertFalse(finish(pending))
            assertNull(PluginApprovals.open.value)
            assertFalse(question.answer.isCompleted)
            ui.waitForIdle()
            ui.onNodeWithText(app.getString(R.string.mod_once)).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.mod_cancel)).assertDoesNotExist()
            assertEquals(1,writes.get())
        } finally {
            work.cancel();PluginHost.registry.uninstall(who.id);rt.permissions.replace(saved)
        }
    }
}
