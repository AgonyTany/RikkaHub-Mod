package me.rerere.mod

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.DirectPluginReceipt
import me.rerere.ai.ui.DirectPluginResult
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.plugins.Catalog
import me.rerere.mod.plugins.Contribution
import me.rerere.mod.plugins.Invocation
import me.rerere.mod.plugins.Kind
import me.rerere.mod.plugins.Registration
import me.rerere.mod.runtime.CallScope
import me.rerere.mod.runtime.ExtensionPlan
import org.junit.Assert.*
import org.junit.Test

/** Tests operate only on an already recorded, successful local result. No load or invocation is run. */
class DirectPluginReceiptTest {
    private val input = UIMessage.user("Compute the local example")
    private val entry = Registration("example.calc", Contribution("main", Kind.CHAT_TOOL, Invocation.DIRECT), 1)
    private val result = DirectPluginResult(entry.owner, entry.id, """{"answer":42}""")
    private val receipt = DirectPluginReceipt(input.id, listOf(result))
    private var attemptedOperations = 0

    private fun plan() = ExtensionPlan(Catalog(emptyList(), listOf(entry)), CallScope("fixture","local",null), setOf(entry.id)) { _,_ ->
        attemptedOperations++
        error("Tests must not execute a tool")
    }

    private fun dispatch() = TurnDispatch.resolve(TurnTags(emptySet(),setOf(entry.owner),"local example"),
        UsageMode.OFF, UsageMode.MANUAL, emptySet(), emptySet())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test fun recordedResultAndCompletedIdentitySurviveOrdinaryApprovalContinuation() = runBlocking {
        val confirmed = UIMessage(role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Tool("local-confirmed","local_tool","{}", output=listOf(UIMessagePart.Text("OK")),
                approvalState=ToolApprovalState.Approved)),directPluginReceipt=receipt)
        val history = json.decodeFromString<List<UIMessage>>(json.encodeToString(listOf(input,confirmed)))
        val restored = TurnPayload.resumableReceipt(history)
        assertEquals(receipt, restored)
        val payload = dispatch().prepare(plan(),false,sourceUserMessageId=input.id,previousReceipt=restored) {
            error("No skill expected")
        }
        assertEquals(setOf(entry.id),payload.completed)
        val extended=payload.attach(history)
        assertTrue(extended.any { it.isSynthetic && it.summaryAsText().contains("answer") && it.summaryAsText().contains("42") })
        assertEquals(history.last(),extended.last())
        assertEquals(0,attemptedOperations)
    }

    @Test fun savingReceiptDoesNotChangeTheExistingReplyOrApprovalDisplay() {
        val confirmed=UIMessage(role=MessageRole.ASSISTANT,
            parts=listOf(UIMessagePart.Tool("confirmed-local","local_tool","{}",output=listOf(UIMessagePart.Text("normal output")),
                approvalState=ToolApprovalState.Approved)))
        val payload=TurnPayload(emptyList(),setOf(result.entryId),receipt=receipt)
        val saved=payload.recordDirectResults(confirmed)
        assertEquals(confirmed.id,saved.id)
        assertEquals(confirmed.parts,saved.parts)
        assertEquals(confirmed,saved.copy(directPluginReceipt=null))
        assertEquals(receipt,saved.directPluginReceipt)
        assertSame(saved,payload.recordDirectResults(saved))
        assertEquals(saved,json.decodeFromString<UIMessage>(json.encodeToString(saved)))
    }

    @Test fun unrelatedOrFreshUserMessageDoesNotRestoreAResultFromAnotherReply() {
        val reply=UIMessage.assistant("done").copy(directPluginReceipt=receipt)
        val another=UIMessage.user("New local example")
        assertNull(TurnPayload.resumableReceipt(listOf(input,reply,another)))
        assertNull(TurnPayload.resumableReceipt(listOf(another,reply)))
        assertNull(TurnPayload.resumableReceipt(listOf(input,UIMessage.assistant("Different reply"))))
        assertEquals(receipt,TurnPayload.resumableReceipt(listOf(input,reply)))
    }

    @Test fun anotherSelectedLoadActionKeepsItsNormalReplyWithoutCreatingANewCall() = runBlocking {
        val loadEntry=Registration("example.notes",Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD),1)
        val entries=listOf(entry,loadEntry)
        val context=ExtensionPlan(Catalog(emptyList(),entries),CallScope("fixture","local",null),entries.map { it.id }.toSet()) { _,_ ->
            attemptedOperations++
            error("No action execution in data tests")
        }
        val task=TurnDispatch.resolve(TurnTags(emptySet(),entries.map { it.owner }.toSet(),"local example"),
            UsageMode.OFF,UsageMode.MANUAL,emptySet(),emptySet())
        val payload=task.prepare(context,false,sourceUserMessageId=input.id,previousReceipt=receipt) {
            error("No skill expected")
        }
        assertEquals(setOf(entry.id),payload.completed)
        val reply=UIMessage(role=MessageRole.ASSISTANT,parts=listOf(UIMessagePart.Tool(
            "local-confirmed", "local_notes", "{}", output=listOf(UIMessagePart.Text("OK")),
            approvalState=ToolApprovalState.Approved)),directPluginReceipt=receipt)
        val history=listOf(input,reply)
        assertSame(history,payload.start(history,emptyList()))
        assertEquals(reply,payload.attach(history).last())
        assertEquals(0,attemptedOperations)
    }

    @Test fun recordingResultLeavesExistingDeclinedAndPendingDisplayStatesUnchanged() {
        val payload=TurnPayload(emptyList(),setOf(result.entryId),receipt=receipt)
        val original=UIMessage(role=MessageRole.ASSISTANT,parts=listOf(
            UIMessagePart.Tool("local-declined","local_tool","{}",approvalState=ToolApprovalState.Denied("cancelled by user")),
            UIMessagePart.Tool("local-pending","local_tool","{}",approvalState=ToolApprovalState.Pending("awaiting choice")),
        ))
        val saved=payload.recordDirectResults(original)
        assertEquals(original.parts,saved.parts)
        assertEquals(receipt,saved.directPluginReceipt)
        assertEquals(0,attemptedOperations)
    }

    @Test fun anOrdinaryMidTurnCheckpointKeepsCompletedResultDataWithoutSelectingAnyPlugin() = runBlocking {
        val checkpoint=UIMessage.user("summary of the current conversation").copy(isContextCheckpoint=true)
        val reply=UIMessage.assistant("Continue this answer").copy(directPluginReceipt=receipt)
        val history=json.decodeFromString<List<UIMessage>>(json.encodeToString(listOf(input,UIMessage.assistant("earlier part"),checkpoint,reply)))
        assertEquals(receipt,TurnPayload.resumableReceipt(history))
        val task=TurnDispatch.resolve(TurnTags.EMPTY,UsageMode.OFF,UsageMode.MANUAL,emptySet(),emptySet())
        val payload=task.prepare(null,false,
            sourceUserMessageId=TurnPayload.inputMessageId(history),previousReceipt=TurnPayload.resumableReceipt(history)) {
            error("No skill expected")
        }
        assertTrue(task.plugins.isEmpty())
        assertEquals(setOf(entry.id),payload.completed)
        assertTrue(payload.attach(history).any { it.isSynthetic && it.toText().contains("42") })
        assertSame(history,payload.start(history,emptyList()))
        assertEquals(0,attemptedOperations)
        assertNull(TurnPayload.resumableReceipt(history+UIMessage.user("a different ordinary turn")))
    }

    @Test fun ordinaryLegacyMessageWithoutReceiptStillDecodes() {
        val old=json.decodeFromString<UIMessage>("""{"role":"assistant","parts":[{"type":"text","text":"ordinary reply"}]}""")
        assertNull(old.directPluginReceipt)
        assertEquals("ordinary reply",old.toText())
        assertEquals(0,attemptedOperations)
    }
}
