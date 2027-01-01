package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise the very same archives produced by the SDK packer, not handwritten test scripts. */
class SdkExampleTest {
    private suspend fun withExample(name:String, id:String, access:List<Access>, mode:Invocation,
        check:suspend (PluginLibrary,PluginRegistry,ScriptRuntime,PluginRow)->Unit) {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val bytes=instrumentation.context.assets.open("sdk/$name.zip").use {it.bounded(PluginPackage.MAX)}
        val app=instrumentation.targetContext
        val root=Files.createTempDirectory(app.cacheDir.toPath(),"sdk-example").toFile()
        val registry=PluginRegistry()
        val runtime=ScriptRuntime(app,registry)
        val previous=runtime.permissions.snapshot()
        val library=PluginLibrary(File(root,"plugins"),registry,runtime)
        try {
            runtime.permissions.replace(Policy())
            library.install(bytes)
            val row=library.state.value.rows.single()
            assertEquals(id,row.spec.id)
            assertEquals(access.map {it.key},row.spec.permissions)
            assertEquals(Kind.CHAT_TOOL,row.spec.contributions.single().kind)
            assertEquals(mode,row.spec.contributions.single().invocation)
            assertFalse(row.version.enabled)
            assertNull(row.version.origin)
            assertFalse(row.version.catalog)
            assertTrue(registry.catalog().entries.isEmpty())
            library.toggle(id,true)
            check(library,registry,runtime,row)
        } finally {
            try {registry.disableAll()} finally {
                try {runtime.permissions.replace(previous)} finally {root.deleteRecursively()}
            }
        }
    }

    private fun plan(registry:PluginRegistry,runtime:ScriptRuntime,approval:Approval=Approval {_,_->false}):ExtensionPlan {
        val catalog=registry.catalog()
        val versions = catalog.chatTools().associateWith { checkNotNull(runtime.approvalVersion(it)) }
        return ExtensionPlan(catalog,CallScope("sdk-test","local-test",null),catalog.chatTools().mapTo(mutableSetOf()) {it.id},versions) {entry,body->
            runtime.invoke(entry,body,approval=approval)
        }
    }

    private fun task(id:String,text:String)=TurnDispatch.resolve(TurnTags(emptySet(),setOf(id),text),
        UsageMode.MANUAL,UsageMode.MANUAL,emptySet(),emptySet())
    private fun input(text:String)=buildJsonObject {put("input",text)}

    @Test fun loadExampleRunsAfterNativeInstall() = runBlocking<Unit> {
        val id="example.sdk.text-count"
        withExample("text-count",id,listOf(Access.RUN),Invocation.LOAD) {library,registry,runtime,row->
            val plan=plan(registry,runtime)
            val tool=ChatExtensions.appendTools(plan,emptyList()).single()
            val text="山 🌿\nA"
            val args=input(text)
            // An explicit LOAD selection dispatches to the ordinary tool approval route.
            val payload=task(id,text).prepare(plan,true) {error("Not a skill")}
            val initial=payload.start(listOf(UIMessage.user(text)),listOf(tool)).last().parts.single() as UIMessagePart.Tool
            assertEquals(tool.name,initial.toolName)
            assertEquals(args,Json.parseToJsonElement(initial.input))
            assertTrue(tool.needsApproval(args))
            val entry=plan.entries(Kind.CHAT_TOOL).single()
            runtime.permissions.replace(Policy(plugins=mapOf(row.subject.key to Rule(choices=mapOf(Access.RUN.key to Choice.DENY)))))
            assertEquals(Outcome.Failure(Fault.DENIED),plan.run(entry,args.toString()))
            runtime.permissions.replace(Policy())
            assertEquals("Code points: 5; Non-whitespace: 3",(tool.execute(args).single() as UIMessagePart.Text).text)
            assertEquals(Outcome.Failure(Fault.SCRIPT),plan.run(entry,"{}"))
            library.toggle(id,false)
            assertEquals(Outcome.Failure(Fault.INACTIVE),plan.run(entry,args.toString()))
            library.remove(id)
            assertTrue(registry.catalog().plugins.isEmpty())
        }
    }

    @Test fun directExampleRequiresPermissionAndReturnsResult() = runBlocking<Unit> {
        val id="example.sdk.text-format"
        withExample("text-format",id,listOf(Access.RUN,Access.CHAT),Invocation.DIRECT) {library,registry,runtime,row->
            val request=task(id,"  山间\r\n\n 地方 \r第三项 ")
            val unapproved=plan(registry,runtime)
            assertTrue(runCatching {request.prepare(unapproved,true) {error("Not a skill")}}.isFailure)
            var asks=0
            val approved=plan(registry,runtime,Approval {caller,access->
                assertEquals(row.subject,caller);assertEquals(Access.CHAT,access);asks++;true
            })
            val result=request.prepare(approved,true) {error("Not a skill")}
            assertEquals(1,asks)
            assertEquals(setOf("$id:main"),result.completed)
            val note=result.attach(emptyList()).single().summaryAsText()
            val value=Json.parseToJsonElement(note.substringAfter('\n')).jsonArray.single().jsonObject
            assertEquals("result",value.getValue("type").jsonPrimitive.content)
            assertEquals(id,value.getValue("id").jsonPrimitive.content)
            assertEquals("1. 山间\n2. 地方\n3. 第三项",Json.parseToJsonElement(value.getValue("content").jsonPrimitive.content).jsonPrimitive.content)
            // The previous one-call approval is not persisted.
            assertTrue(runCatching {request.prepare(unapproved,true) {error("Not a skill")}}.isFailure)
            runtime.permissions.replace(Policy(plugins=mapOf(row.subject.key to Rule(choices=mapOf(Access.CHAT.key to Choice.DENY)))))
            assertTrue(runCatching {request.prepare(approved,true) {error("Not a skill")}}.isFailure)
            assertEquals(1,asks)
            library.remove(id)
            assertTrue(registry.catalog().entries.isEmpty())
            assertEquals(Outcome.Failure(Fault.INACTIVE),approved.run(approved.entries(Kind.CHAT_TOOL).single(),input("x").toString()))
        }
    }

    @Test fun templateExampleRunsAfterNativeInstall() = runBlocking<Unit> {
        val id="example.echo"
        withExample("basic-tool",id,listOf(Access.RUN,Access.CHAT),Invocation.DIRECT) {library,registry,runtime,row->
            val plan=plan(registry,runtime)
            val entry=plan.entries(Kind.CHAT_TOOL).single()
            val text="你好，SDK"
            val args=input(text).toString()
            assertEquals(Outcome.Failure(Fault.DENIED),plan.run(entry,args))
            runtime.permissions.replace(Policy(plugins=mapOf(row.subject.key to Rule(choices=mapOf(Access.CHAT.key to Choice.ALLOW)))))
            val result=plan.run(entry,args) as Outcome.Success
            assertEquals(buildJsonObject {put("text",text)},Json.parseToJsonElement(result.json))
            library.remove(id)
            assertEquals(Outcome.Failure(Fault.INACTIVE),plan.run(entry,args))
        }
    }
}
