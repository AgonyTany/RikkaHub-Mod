package me.rerere.mod

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.EOFException
import java.net.SocketException
import javax.net.ssl.SSLHandshakeException

class QuickPolicyTest {
    @Test fun allCategoriesAndDisabledVisible() {
        val rows=Category.entries.mapIndexed { index,category ->
            val spec=PluginManifest("p$index","Sample","1.0.0",category,1)
            PluginRow(spec,Installed("a".repeat(64),enabled=index!=1),Identity(spec.id,"b".repeat(64)))
        }
        val list=LibraryState(rows).quickRows()
        assertEquals(3,list.size);assertEquals(listOf(true,false,true),list.map {it.enabled})
        assertEquals(3,LibraryState(rows,paused=true).quickRows().count { !it.enabled })
    }
    @Test fun explicitQueuesOnceWithOptionalHelper()=runBlocking {
        val tags=TurnTags(emptySet(),setOf("chosen"),"do it")
        val enabled=setOf("chosen","helper")
        val dispatch=TurnDispatch.resolve(tags,UsageMode.MIXED,UsageMode.MIXED,emptySet(),enabled)
        val entries=enabled.map {Registration(it,Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD),1)}
        val plan=ExtensionPlan(Catalog(emptyList(),entries),CallScope("a","c",null),entries.map{it.id}.toSet()){_,_->error("No pre-approval execution")}
        val tools=ChatExtensions.appendTools(plan,emptyList());assertEquals(2,tools.size)
        val payload=dispatch.prepare(plan,true){error("no skill")}
        val history=listOf(UIMessage.user("do it"))
        val selected=payload.start(history,tools).last().parts.single() as UIMessagePart.Tool
        assertEquals(plan.tools(emptySet()).single {it.entry.owner=="chosen"}.wireName,selected.toolName)
        assertFalse(selected.isExecuted);assertSame(history,payload.start(history,tools))
        val normal=TurnDispatch.resolve(TurnTags.EMPTY,UsageMode.MIXED,UsageMode.MIXED,emptySet(),enabled)
        assertEquals(enabled,normal.plugins);assertSame(history,normal.prepare(plan,true){""}.start(history,tools))
    }
    @Test fun networkCausesAreDistinct() {
        assertEquals(R.string.mod_net_handshake,NetworkReason.resource(IOException(SSLHandshakeException("test"))))
        assertEquals(R.string.mod_net_reset,NetworkReason.resource(SocketException("Connection reset")))
        assertEquals(R.string.mod_net_eof,NetworkReason.resource(EOFException()))
        assertEquals(R.string.mod_net_other,NetworkReason.resource(IOException("unrelated")))
    }
}
