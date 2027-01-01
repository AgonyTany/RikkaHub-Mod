package me.rerere.mod

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

/** Plain local positive presentation fixture: the current receipt is valid;
 * each inert native fixture only returns text, never calling a service. */
class NativeDelegateCurrentStateTest {
    @Test fun ordinaryApprovedNativeTextDelegatesReadCurrentReceiptBeforeDelivery() = runBlocking {
        val names=linkedMapOf("search_web" to Port.SEARCH,"use_skill" to Port.SKILL,
            "mcp__fixture__read" to Port.MCP,"recent_chats" to Port.HISTORY,"memory_list" to Port.MEMORY)
        for ((name,port) in names) {
            val events=mutableListOf<String>()
            val testInput=buildJsonObject { put("name",name);put("args",buildJsonObject {}) }.toString()
            val inert=Tool(name=name,description="Local text fixture",needsApproval={
                events.add("original-approval");false
            },execute={
                events.add("local-text"); listOf(UIMessagePart.Text("ordinary-result"))
            })
            val call=NativeCall(Identity("local-fixture","a".repeat(64)),CallScope("a","local-conversation",null),testInput) {
                events.add("current-receipt");true
            }
            val result=ChatExtensions.nativePorts(listOf(inert)).getValue(port).call(call)
            assertEquals("\"ordinary-result\"",result)
            assertEquals("Normal receipt check at the local text delivery boundary for $port",
                listOf("original-approval","current-receipt","local-text"),events)
        }
    }

    @Test fun receiptMetadataReadsCurrentRevisionWithoutExecutingAnyNativeWork() {
        val initialRevision=7
        var userSettingRevision=initialRevision
        val receipt=NativeCall(Identity("local-fixture","b".repeat(64)),CallScope("a","local-conversation",null),"{}") {
            userSettingRevision==initialRevision
        }
        receipt.requireCurrentReceipt()
        // Metadata only. There is no registered tool, adapter or execute call.
        userSettingRevision++
        val result=runCatching { receipt.requireCurrentReceipt() }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals("Permission or plugin changed",result.exceptionOrNull()?.message)
    }

    @Test fun ordinaryWorkspaceTextChecksExistingRouteBeforeCurrentReceiptAndReturnsText() = runBlocking {
        val events=mutableListOf<String>()
        val scope=CallScope("a","local-conversation","local-workspace")
        val route=WorkspaceRoute("local-workspace","fixture","/workspace",false,current={
            events.add("route"); true
        })
        val tool=Tool(name="workspace_read_file",description="Pure text fixture",
            needsApproval={ events.add("original-approval");false },
            execute={
                events.add("local-text")
                assertEquals("/workspace/report.txt",it.jsonObject.getValue("path").jsonPrimitive.content)
                assertEquals("fixture",it.jsonObject.getValue("workspace").jsonPrimitive.content)
                listOf(UIMessagePart.Text("ordinary-result"))
            })
        val input=buildJsonObject {
            put("name",tool.name)
            put("args",buildJsonObject { put("path","report.txt") })
        }
        val receipt=NativeCall(Identity("local-fixture","c".repeat(64)),scope,input.toString()) {
            events.add("current-receipt");true
        }
        val result=ChatExtensions.nativePorts(listOf(tool),route).getValue(Port.FILE_READ).call(receipt)
        assertEquals("\"ordinary-result\"",result)
        assertEquals(listOf("original-approval","original-approval","route","current-receipt","local-text"),events)
    }
}
