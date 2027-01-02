package me.rerere.mod

import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

/** Synthetic immutable metadata; no plugin registration/start, script, network or actual tool execution. */
class ExplicitReferenceContractTest {
    private fun load(key:String,priority:Int=0)=Contribution(key,Kind.CHAT_TOOL,Invocation.LOAD,priority)
    private fun direct(key:String,mode:Invocation=Invocation.DIRECT)=Contribution(key,Kind.CHAT_TOOL,mode)
    private fun row(id:String,vararg contributions:Contribution):PluginRow {
        val spec=PluginManifest(id,id,"1.0.0",Category.TOOL,1,contributions=contributions.toList()).also { it.validate() }
        return PluginRow(spec,Installed("a".repeat(64),enabled=true),Identity(id,"b".repeat(64)))
    }
    private fun state(vararg rows:PluginRow)=LibraryState(rows.toList(),activeToolOwners=rows.mapTo(linkedSetOf()){it.spec.id})
    private fun mention(row:PluginRow)=Mention("plugin",row.spec.id,row.spec.name)
    private fun catalog(vararg rows:PluginRow)=Catalog(
        rows.map { PluginStatus(it.spec,PluginState.ACTIVE) },
        rows.flatMap { row -> row.spec.contributions.map { Registration(row.spec.id,it,1) } }
    )
    private fun plan(vararg rows:PluginRow):ExtensionPlan {
        val snapshot=catalog(*rows)
        return ExtensionPlan(snapshot,CallScope("ordinary","fixture",null),snapshot.entries.mapTo(linkedSetOf()) { it.id }) { _,_->error("No action execution in a metadata test") }
    }
    @Test fun pickerOnlyOffersDeterminablePrimaryAndAutomaticDirectoryKeepsAllTools() {
        val single=row("single",load("one"))
        val main=row("main",load("main"),load("helper",100))
        val action=row("action",direct("primary"),load("helper"))
        val workflow=row("workflow",direct("primary",Invocation.WORKFLOW))
        val many=row("many",load("one",100),load("two"))
        val actions=row("actions",direct("one"),direct("two",Invocation.WORKFLOW))
        val all=listOf(single,main,action,workflow,many,actions)
        // Check the direct/workflow choice as data only; never run either action.
        assertEquals("primary",explicitPrimary(action.spec.contributions)?.key)
        assertEquals(Invocation.WORKFLOW,explicitPrimary(workflow.spec.contributions)?.invocation)
        assertNull(explicitPrimary(many.spec.contributions))
        assertNull(explicitPrimary(actions.spec.contributions))
        val expected=listOf(single,main,action,workflow).map(::mention)
        for(mode in listOf("AUTO","MANUAL","MIXED")) {
            val availability=state(*all.toTypedArray()).referenceAvailability(mode)
            assertEquals(expected,availability.candidates)
            assertEquals(setOf("plugin:many","plugin:actions"),availability.unavailable(all.map(::mention)))
        }
        val ordinary=plan(*all.toTypedArray()).tools(emptySet())
        assertEquals(all.sumOf { it.spec.contributions.size },ordinary.size)
    }
    @Test fun clickRejectsChangedPrimaryEvenWhenNameAndOwnerStayTheSame() {
        val old=row("tool",load("main"))
        val now=row("tool",load("one"),load("two"))
        val ref=mention(old)
        assertTrue(state(old).canSelectPluginReference(ref,"MIXED",catalog(old)))
        assertFalse(state(old).canSelectPluginReference(ref,"MIXED",catalog(now)))
        // Ordinary metadata restore; a newly unambiguous live catalogue is selectable again.
        assertTrue(state(old).canSelectPluginReference(ref,"MIXED",catalog(old)))
    }
    @Test fun freshAmbiguousReferenceFailsBeforeAnySelectedSkillIsLoaded() = runBlocking {
        val many=row("many",load("one"),load("two"))
        val actions=row("actions",direct("one"),direct("two",Invocation.WORKFLOW))
        for (ambiguous in listOf(many,actions)) {
            var metadataLoads=0
            val dispatch=TurnDispatch.resolve(TurnTags(setOf("notes"),setOf(ambiguous.spec.id),"ordinary"),
                UsageMode.MANUAL,UsageMode.MANUAL,emptySet(),emptySet())
            val failed=runCatching { dispatch.prepare(plan(ambiguous),true) { metadataLoads++;"Local fixture text" } }.exceptionOrNull()
            assertTrue(failed is IllegalArgumentException)
            assertEquals("Must reject the unresolved fresh reference before any work",0,metadataLoads)
        }
    }
    @Test fun ordinaryContinuationDoesNotRequireNewPrimarySelection() = runBlocking {
        val many=row("many",load("one"),load("two"))
        val dispatch=TurnDispatch.resolve(TurnTags(emptySet(),setOf("many"),"ordinary"),
            UsageMode.OFF,UsageMode.MANUAL,emptySet(),emptySet())
        val p=plan(many)
        val payload=dispatch.prepare(p,false) { error("No skill expected") }
        assertTrue(payload.completed.isEmpty())
        val input=listOf(me.rerere.ai.ui.UIMessage.user("ordinary"))
        assertSame(input,payload.start(input,emptyList()))
        assertEquals(2,p.tools(emptySet()).size)
    }
    @Test fun explicitLoadUsesMainNotHigherPriorityHelperAndKeepsDirectory() = runBlocking {
        val owner=row("ordinary",load("helper",100),load("main"))
        val p=plan(owner)
        val dispatch=TurnDispatch.resolve(TurnTags(emptySet(),setOf(owner.spec.id),"ordinary"),
            UsageMode.OFF,UsageMode.MANUAL,emptySet(),emptySet())
        val payload=dispatch.prepare(p,true) { error("No skill expected") }
        val descriptors=p.tools(emptySet())
        val toolNames=descriptors.map { descriptor ->
            me.rerere.ai.core.Tool(descriptor.wireName,"Synthetic metadata only",execute={error("No tool executed")})
        }
        val history=listOf(me.rerere.ai.ui.UIMessage.user("ordinary"))
        val initial=payload.start(history,toolNames).last().parts.single() as me.rerere.ai.ui.UIMessagePart.Tool
        assertEquals(descriptors.single { it.entry.spec.key=="main" }.wireName,initial.toolName)
        assertEquals(2,descriptors.size)
        assertTrue(payload.completed.isEmpty())
    }
    @Test fun skillDraftWarnsOnlyWhenExplicitModeIsUnavailableWithoutChangingReference() {
        val skill=Mention("skill","local-notes","Local notes")
        val refs=listOf(skill)
        for(mode in listOf("AUTO","OFF","invalid")) {
            val availability=(null as LibraryState?).referenceAvailability("MIXED",mode)
            assertEquals(setOf(skill.key),availability.unavailable(refs))
            assertEquals(listOf(ReferenceIssue.SKILL_MODE_UNAVAILABLE),availability.issues(refs))
            assertFalse(canSelectSkillReference(mode))
            assertEquals(listOf(skill),refs)
        }
        for(mode in listOf("MANUAL","MIXED")) {
            val availability=(null as LibraryState?).referenceAvailability("MIXED",mode)
            assertTrue(availability.unavailable(refs).isEmpty())
            assertTrue(canSelectSkillReference(mode))
        }
    }
    @Test fun ambiguousPrimaryHasSpecificUnavailableReasonForDraftAndStaleClick() {
        val old=row("tool",load("main"))
        val now=row("tool",load("one"),load("two"))
        val ref=mention(old)
        assertEquals(listOf(ReferenceIssue.PLUGIN_PRIMARY_AMBIGUOUS),state(now).referenceAvailability("MIXED").issues(listOf(ref)))
        assertEquals(ReferenceIssue.PLUGIN_PRIMARY_AMBIGUOUS,state(old).pluginReferenceIssue(ref,"MIXED",catalog(now)))
        assertEquals(ReferenceIssue.PLUGIN_UNAVAILABLE,state(old).pluginReferenceIssue(ref,"OFF",catalog(old)))
    }
    @Test fun skillDispatchKeepsExistingAutoOffAndExplicitModes() = runBlocking {
        val tags=TurnTags(setOf("selected"),emptySet(),"ordinary")
        for(mode in UsageMode.entries) {
            val task=TurnDispatch.resolve(tags,mode,UsageMode.OFF,setOf("default"),emptySet())
            val loaded=mutableListOf<String>()
            task.prepare(null,true) { loaded.add(it);"Synthetic notes" }
            val explicit=mode==UsageMode.MANUAL || mode==UsageMode.MIXED
            assertEquals(if(explicit) listOf("selected") else emptyList<String>(),loaded)
            assertEquals(mode==UsageMode.AUTO || mode==UsageMode.MIXED,task.allowMcpSkills)
            assertEquals(mode.resolve(setOf("default"),tags.skills),task.skills)
        }
    }
}
