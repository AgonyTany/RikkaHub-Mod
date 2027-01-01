package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.Identity
import org.junit.Assert.*
import org.junit.Test

class PluginReferenceAvailabilityTest {
    private val ref=Mention("plugin","fish","TinyFish")
    private val skill=Mention("skill","doc","Document")
    private fun row(id:String,name:String,kind:Kind=Kind.CHAT_TOOL,enabled:Boolean=true):PluginRow {
        val spec=PluginManifest(id,name,"1.0.0",Category.TOOL,1,
            contributions=listOf(Contribution("main",kind,if(kind==Kind.CHAT_TOOL) Invocation.LOAD else null)))
        return PluginRow(spec,Installed("a".repeat(64),enabled=enabled),Identity(id,"b".repeat(64)))
    }
    private fun state(owners:Set<String> = setOf("fish"),paused:Boolean=false,error:Boolean=false) =
        LibraryState(listOf(row("fish","TinyFish"),row("helper","Helper",Kind.SERVICE),row("disabled","Disabled",enabled=false)),
            paused,error,owners)

    @Test fun onlyCurrentActiveToolsAreSuggestedInExplicitModes() {
        val lib=state(setOf("fish","helper","disabled"),error=true)
        for(mode in listOf("AUTO","MANUAL","MIXED"))
            assertEquals(listOf(ref),lib.referenceAvailability(mode).candidates)
        for(mode in listOf("OFF","unknown"))
            assertTrue(lib.referenceAvailability(mode).candidates.isEmpty())
        assertTrue(state(emptySet()).referenceAvailability("MIXED").candidates.isEmpty())
        assertTrue(state(paused=true).referenceAvailability("MIXED").candidates.isEmpty())
    }

    @Test fun stalePickerCannotInsertAfterDisableOrRename() {
        val available=state().referenceAvailability("MIXED")
        assertTrue(available.canSelect(ref,setOf("fish")))
        assertFalse(available.canSelect(ref,emptySet()))
        assertFalse(available.canSelect(ref.copy(name="Old label"),setOf("fish")))
        assertFalse(state(paused=true).referenceAvailability("MIXED").canSelect(ref,setOf("fish")))
        assertFalse(state().referenceAvailability("OFF").canSelect(ref,setOf("fish")))
        assertFalse(available.canSelect(skill,setOf("doc")))
    }

    @Test fun pendingSnapshotDoesNotMislabelDraftButCannotOfferUnverifiedCandidates() {
        val pending=(null as LibraryState?).referenceAvailability("MIXED")
        assertFalse(pending.observed)
        assertTrue(pending.unavailable(listOf(ref,skill)).isEmpty())
        assertFalse(pending.canSelect(ref,setOf("fish")))
        assertEquals(setOf(ref.key),(null as LibraryState?).referenceAvailability("OFF").unavailable(listOf(ref,skill)))
    }

    @Test fun disabledPausedRemovedAndRestoredReferencePreserveTextAndMetadata() {
        val refs=InlineRefs();val field=TextFieldState("#")
        refs.insert(field,TextRange(0,1),ref)
        field.edit { append(" $");selection=TextRange(length) }
        refs.insert(field,TextRange(2,3),skill)
        val raw=field.text.toString()
        val original=refs.message(raw)
        val tags=refs.active(raw)
        assertEquals(setOf(ref.key,skill.key),refs.ids(raw))
        assertTrue(state().referenceAvailability("MIXED").unavailable(tags).isEmpty())
        for(lib in listOf(state(emptySet()),state(paused=true),LibraryState())) {
            assertEquals(setOf(ref.key),lib.referenceAvailability("MIXED").unavailable(tags))
            assertEquals(original,refs.message(raw))
        }
        assertEquals(setOf(ref.key),state().referenceAvailability("OFF").unavailable(tags))
        assertTrue(state().referenceAvailability("MANUAL").unavailable(tags).isEmpty())
        val other=InlineRefs();val restored=other.restore(original)
        assertEquals(original,other.message(restored))
        assertEquals(setOf(ref.key),state(emptySet()).referenceAvailability("MIXED").unavailable(other.active(restored)))
    }

    private fun register(registry:PluginRegistry,row:PluginRow) {
        registry.install(row.spec) { object:Plugin {
            override fun start(context:PluginContext) { context.register("main",object:Binding{}) }
        } }
    }

    @Test fun clickRejectsSupersededLabelDuringAndAfterOrdinaryUpdate() {
        val registry=PluginRegistry()
        val old=row(ref.id,"TinyFish")
        val updated=row(ref.id,"New name").let { it.copy(spec=it.spec.copy(version="2.0.0")) }
        register(registry,old);registry.enable(ref.id)
        val oldState=LibraryState(listOf(old),activeToolOwners=setOf(ref.id))
        assertTrue(oldState.canSelectPluginReference(ref,"MIXED",registry.catalog()))
        registry.uninstall(ref.id);register(registry,updated)
        assertFalse(oldState.canSelectPluginReference(ref,"MIXED",registry.catalog()))
        registry.enable(ref.id)
        // The registered label changed before the current library snapshot catches up.
        assertFalse(oldState.canSelectPluginReference(ref,"MIXED",registry.catalog()))
        val current=LibraryState(listOf(updated),activeToolOwners=setOf(ref.id))
        assertFalse(current.canSelectPluginReference(ref,"MIXED",registry.catalog()))
        assertTrue(current.canSelectPluginReference(ref.copy(name="New name"),"MIXED",registry.catalog()))
    }

    @Test fun clickRechecksModePausedAndDisabledStateBeforeOrdinaryRestore() {
        val registry=PluginRegistry();val tool=row(ref.id,ref.name)
        register(registry,tool);registry.enable(ref.id)
        val current=LibraryState(listOf(tool),activeToolOwners=setOf(ref.id))
        for(mode in listOf("AUTO","MANUAL","MIXED"))
            assertTrue(current.canSelectPluginReference(ref,mode,registry.catalog()))
        for(mode in listOf("OFF","unknown"))
            assertFalse(current.canSelectPluginReference(ref,mode,registry.catalog()))
        assertFalse((null as LibraryState?).canSelectPluginReference(ref,"MIXED",registry.catalog()))
        registry.disableAll()
        assertFalse(current.copy(paused=true,activeToolOwners=emptySet()).canSelectPluginReference(ref,"MIXED",registry.catalog()))
        assertFalse(current.canSelectPluginReference(ref,"MIXED",registry.catalog()))
        registry.enable(ref.id)
        assertFalse(current.copy(paused=true).canSelectPluginReference(ref,"MIXED",registry.catalog()))
        assertFalse(current.copy(rows=listOf(tool.copy(version=tool.version.copy(enabled=false)))).canSelectPluginReference(ref,"MIXED",registry.catalog()))
        assertTrue(current.canSelectPluginReference(ref,"MANUAL",registry.catalog()))
    }

}
