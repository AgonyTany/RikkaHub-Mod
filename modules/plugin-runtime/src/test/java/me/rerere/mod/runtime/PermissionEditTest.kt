package me.rerere.mod.runtime

import org.junit.Assert.*
import org.junit.Test

class PermissionEditTest {
    private class Store(var text:String?=null):PolicyStore {
        override fun load()=text
        override fun save(value:String) { text=value }
    }
    private val subject=Identity("fixture","a".repeat(64))
    private val other=Identity("other","b".repeat(64))

    @Test fun stalePluginEditCannotOverwriteLatestGlobalOrOtherPluginSettings() {
        val store=Store()
        val engine=PermissionEngine(store)
        val draft=engine.beginEdit(subject)
        val latest=Policy(defaults=mapOf(Access.RUN.key to Choice.DENY),plugins=mapOf(other.key to Rule(Mode.STANDARD)))
        engine.replace(latest)
        val bytes=store.text
        assertTrue(runCatching { engine.applyEdit(draft,Rule(choices=mapOf(Access.CHAT.key to Choice.ASK))) }.exceptionOrNull() is PermissionEditConflict)
        assertEquals(latest,engine.snapshot())
        assertEquals(bytes,store.text)
        val reopened=engine.beginEdit(subject)
        assertEquals(subject,reopened.subject)
        engine.applyEdit(reopened,Rule(choices=mapOf(Access.CHAT.key to Choice.ASK)))
        assertEquals(latest.copy(plugins=latest.plugins+(subject.key to Rule(choices=mapOf(Access.CHAT.key to Choice.ASK)))),engine.snapshot())
    }

    @Test fun globalAndPluginDraftsAreSingleRevisionAndKeepTheirScope() {
        val engine=PermissionEngine(Store())
        val global=engine.beginEdit(null)
        val plugin=engine.beginEdit(subject)
        assertNull(global.subject)
        assertEquals(subject,plugin.subject)
        engine.applyEdit(plugin,Rule(Mode.STANDARD,mapOf(Access.RUN.key to Choice.DENY)))
        assertTrue(runCatching { engine.applyEdit(global,Rule(Mode.DEVELOPER)) }.exceptionOrNull() is PermissionEditConflict)
        val newGlobal=engine.beginEdit(null)
        engine.applyEdit(newGlobal,Rule(Mode.STANDARD,mapOf(Access.CHAT.key to Choice.ASK)))
        assertEquals(Choice.DENY,engine.snapshot().plugins.getValue(subject.key).choices[Access.RUN.key])
        assertEquals(Choice.ASK,engine.snapshot().defaults[Access.CHAT.key])
        assertEquals(Mode.STANDARD,engine.snapshot().mode)
        assertTrue(runCatching { engine.applyEdit(newGlobal,Rule(Mode.STANDARD)) }.exceptionOrNull() is PermissionEditConflict)
    }

    @Test fun draftCannotBeAppliedToAnotherEngineWithSameRevision() {
        val a=PermissionEngine(Store());val b=PermissionEngine(Store())
        val draft=a.beginEdit(subject)
        assertTrue(runCatching { b.applyEdit(draft,Rule(Mode.DEVELOPER)) }.exceptionOrNull() is PermissionEditConflict)
        assertEquals(Policy(),b.snapshot())
    }
}
