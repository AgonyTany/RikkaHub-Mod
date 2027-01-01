package me.rerere.mod.runtime

import me.rerere.mod.plugins.*
import org.junit.Assert.*
import org.junit.Test

class ExtensionPlanApprovalVersionTest {
    @Test fun approvalIdentityIsStableSnapshotWithoutChangingToolName() {
        val entry=Registration("normal_text",Contribution("preview",Kind.CHAT_TOOL,Invocation.LOAD),1)
        val next=entry.copy(generation=2)
        val old=ApprovalVersion(Identity(entry.owner,"a".repeat(64)),"1.0.0")
        val updated=ApprovalVersion(Identity(entry.owner,"b".repeat(64)),"1.1.0")
        val scope=CallScope("local","ordinary",null)
        val values=mutableMapOf(entry to old)
        val before=ExtensionPlan(Catalog(emptyList(),listOf(entry)),scope,setOf(entry.id),values) {_,_->error("Metadata only")}
        values[entry]=updated
        val after=ExtensionPlan(Catalog(emptyList(),listOf(next)),scope,setOf(next.id),mapOf(next to updated)) {_,_->error("Metadata only")}
        assertEquals(old,before.approvalVersion(entry))
        assertEquals(updated,after.approvalVersion(next))
        assertEquals(before.tools(emptySet()).single().wireName,after.tools(emptySet()).single().wireName)
    }
}
