package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.core.MessageRole
import me.rerere.mod.runtime.*
import me.rerere.mod.plugins.*
import org.junit.Assert.*
import org.junit.Test

class DispatchTest {
    private val tags=TurnTags(setOf("writer"),setOf("calc"),"task")
    private val scope=CallScope("a","c",null)
    private fun dispatch()=TurnDispatch.resolve(tags,UsageMode.MIXED,UsageMode.MANUAL,setOf("default"),setOf("other"))
    private fun plan(mode:Invocation,adapter:CallAdapter):ExtensionPlan {
        val entry=Registration("calc",Contribution("main",Kind.CHAT_TOOL,mode),1)
        return ExtensionPlan(Catalog(emptyList(),listOf(entry)),scope,setOf(entry.id),
            mapOf(entry to ApprovalVersion(Identity(entry.owner,"a".repeat(64)),"1.0.0")),adapter)
    }
    @Test fun modesAndDefaults() {
        val base=setOf("base");val chosen=setOf("chosen")
        assertEquals(base,UsageMode.AUTO.resolve(base,chosen))
        assertEquals(chosen,UsageMode.MANUAL.resolve(base,chosen))
        assertEquals(base+chosen,UsageMode.MIXED.resolve(base,chosen))
        assertTrue(UsageMode.OFF.resolve(base,chosen).isEmpty())
        assertEquals(setOf("default","writer"),dispatch().skills)
        assertEquals(setOf("calc"),dispatch().plugins)
    }
    @Test fun onlyCurrentRealUserSelection() {
        val refs=InlineRefs();val field=TextFieldState("#")
        refs.insert(field,TextRange(0,1),Mention("plugin","calc","Calc"))
        val user=UIMessage(role=MessageRole.USER,parts=listOf(refs.message(field.text.toString()+" task")))
        val bot=user.copy(role=MessageRole.ASSISTANT)
        assertEquals(setOf("calc"),TurnTags.read(listOf(user,bot)).plugins)
        assertTrue(TurnTags.read(listOf(bot)).plugins.isEmpty())
        assertTrue(TurnTags.read(listOf(user,UIMessage.user("#Calc"))).plugins.isEmpty())
        assertTrue(TurnTags.read(listOf(user.copy(isSynthetic=true))).plugins.isEmpty())
        assertEquals("task",TurnTags.read(listOf(user)).input)
    }
    @Test fun prepareOnceAcrossRetriesAndCompression() = runBlocking {
        var runs=0;var loads=0
        val p=plan(Invocation.DIRECT) { _,_->runs++;Outcome.Success("42") }
        val selected=dispatch().prepare(p,true) {loads++;"SKILL BODY"}
        repeat(3) {
            val next=selected.attach(listOf(UIMessage.user("question")))
            assertEquals(2,next.size);assertTrue(next.first().isSynthetic)
            val body=(next.first().parts.single() as UIMessagePart.Text).text
            assertTrue(body.contains("SKILL BODY") && body.contains("42"))
        }
        assertEquals(1,runs);assertEquals(1,loads)
        assertTrue(ChatExtensions.appendTools(p,emptyList(),selected.completed).isEmpty())
        dispatch().prepare(p,false) {"SKILL BODY"}
        assertEquals(1,runs)
    }
    @Test fun toolLoadingIsNotExecution() = runBlocking {
        val p=plan(Invocation.LOAD) { _,_->error("premature execution") }
        val selected=dispatch().prepare(p,true) {"body"}
        val tool=ChatExtensions.appendTools(p,emptyList(),selected.completed).single()
        assertTrue(selected.attach(emptyList()).first().summaryAsText().contains(tool.name))
    }
    @Test fun failClosed() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { dispatch().prepare(null,true){"body"} } }
        val p=plan(Invocation.WORKFLOW) { _,_->Outcome.Success("""{"nativeCall":{}}""") }
        assertThrows(IllegalStateException::class.java) { runBlocking { dispatch().prepare(p,true){"body"} } }
    }
}
