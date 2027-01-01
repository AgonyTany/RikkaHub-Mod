package me.rerere.mod

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

class ChatExtensionsTest {
    private val scope = CallScope("a","c",null)
    private val item = Registration("sample",Contribution("go", Kind.CHAT_TOOL,Invocation.LOAD),1)
    private val hook = Registration("sample",Contribution("before", Kind.HOOK,hook=HookPoint.USER_TEXT),1)
    private fun plan(vararg items: Registration, adapter: CallAdapter) = ExtensionPlan(
        Catalog(emptyList(),items.toList()),scope,items.map { it.id }.toSet(),
        items.associateWith { ApprovalVersion(Identity(it.owner,"a".repeat(64)),"1.0.0") },adapter
    )
    @Test fun noPluginsIsIdentity() = runBlocking {
        val native = emptyList<Tool>()
        val msgs = emptyList<UIMessage>()
        assertSame(native,ChatExtensions.appendTools(null,native))
        assertSame(msgs,ChatExtensions.transform(null,msgs,HookPoint.USER_TEXT))
        assertNull(PluginHost.plan(scope))
    }
    @Test fun protectsHistoryAndOriginal() = runBlocking {
        val p = plan(hook) { _, json -> check(json == "\"new\""); Outcome.Success("\"changed\"") }
        val msgs = listOf("old","new").map { UIMessage(role=MessageRole.USER,parts=listOf(UIMessagePart.Text(it))) }
        val out=ChatExtensions.transform(p,msgs,HookPoint.USER_TEXT)
        assertSame(msgs.first(),out.first())
        assertEquals("new",(msgs.last().parts.single() as UIMessagePart.Text).text)
        assertEquals("changed",(out.last().parts.single() as UIMessagePart.Text).text)
    }
    @Test fun toolMappingAndCollision() = runBlocking {
        val p=plan(item,item) { _, _ -> Outcome.Success("\"ok\"") }
        val tool=ChatExtensions.appendTools(p,emptyList()).single()
        val args=buildJsonObject { put("input","hello") }
        assertTrue(tool.needsApproval(args))
        assertEquals("sample",tool.approvalTarget?.pluginId)
        assertEquals("go",tool.approvalTarget?.contribution)
        assertEquals("1.0.0",tool.approvalTarget?.version)
        assertEquals("a".repeat(64),tool.approvalTarget?.digest)
        assertEquals("ok",(tool.execute(args).single() as UIMessagePart.Text).text)
        assertEquals(1,ChatExtensions.appendTools(p,listOf(tool)).size)
    }
    @Test fun approvalProtectedToolsNotDelegated() {
        val native=Tool(name="mcp__a__b",description="",needsApproval={true},execute={error("must not run")})
        val port=ChatExtensions.nativePorts(listOf(native)).getValue(Port.MCP)
        val call=NativeCall(Identity("demo","1".repeat(64)),scope,"""{"name":"mcp__a__b","args":{}}""")
        val e=assertThrows(IllegalStateException::class.java) { runBlocking { port.call(call) } }
        assertEquals("Use the original approval flow",e.message)
    }

    @Test fun signedTextNeverReachesHookWhileOrdinaryTextStillTransforms() = runBlocking {
        val assistantHook = Registration("sample", Contribution("after", Kind.HOOK, hook=HookPoint.ASSISTANT_TEXT), 1)
        val calls = mutableListOf<String>()
        val p = plan(assistantHook) { _, json -> calls.add(json); Outcome.Success("\"converted\"") }
        val signed = UIMessagePart.Text("answer", buildJsonObject { put("thoughtSignature", "fixture") })
        val ordinary = UIMessagePart.Text("display")
        val reason = UIMessagePart.Reasoning("thought", metadata=buildJsonObject { put("signature", "fictional") })
        val original = UIMessage(role=MessageRole.ASSISTANT, parts=listOf(signed,ordinary,reason))
        val changed = ChatExtensions.transform(p,listOf(original),HookPoint.ASSISTANT_TEXT).single()
        assertEquals(listOf("\"display\""),calls)
        assertSame(signed,changed.parts[0])
        assertEquals(UIMessagePart.Text("converted"),changed.parts[1])
        assertSame(reason,changed.parts[2])
    }
}
