package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import org.junit.Test
import org.junit.Assert.*

class InlineRefsTest {
    private val ref=Mention("plugin","fish","TinyFish")
    @Test fun syntax() {
        for (s in listOf("#", "＃", "hi #a", "\n＃中文")) assertEquals("plugin",extensionQuery(s,s.length)?.type)
        for (s in listOf("$", "＄", "hi ＄ppt")) assertEquals("skill",extensionQuery(s,s.length)?.type)
        for (s in listOf("# Heading","\$100","a#fish","`#x","@folder","```\n#x","##")) assertNull(extensionQuery(s,s.length))
    }
    @Test fun metadataRoundTripAndDuplicate() {
        val refs=InlineRefs(); val f=TextFieldState("#")
        refs.insert(f,TextRange(0,1),ref)
        f.edit { append("#");selection=TextRange(length) }
        refs.insert(f,TextRange(1,2),ref)
        assertEquals(1,f.text.length)
        val part=refs.message("请用 "+f.text+" 处理")
        assertEquals("请用 TinyFish 处理",part.text)
        val restored=InlineRefs();val raw=restored.restore(part)
        assertEquals(setOf(ref.key),restored.ids(raw))
        assertEquals(part,restored.message(raw))
        assertTrue(restored.ids("#TinyFish").isEmpty())
    }
    @Test fun editedAndStale() {
        val refs=InlineRefs();val f=TextFieldState("#")
        refs.insert(f,TextRange(0,1),ref)
        val part=refs.message(f.text.toString())
        assertEquals("other",refs.restore(part.copy(text="other")))
        assertTrue(refs.ids("other").isEmpty())
        val g=TextFieldState("#z");refs.insert(g,TextRange(0,1),ref)
        assertEquals("#z",g.text.toString())
    }

    @Test fun unusableNativeNameDoesNotHideOtherCandidates() {
        fun row(id:String,name:String,enabled:Boolean=true):PluginRow {
            val spec=me.rerere.mod.plugins.PluginManifest(
                id,name,"1.0.0",me.rerere.mod.plugins.Category.TOOL,1,
                contributions=listOf(me.rerere.mod.plugins.Contribution("echo",me.rerere.mod.plugins.Kind.CHAT_TOOL,
                    me.rerere.mod.plugins.Invocation.LOAD)),
                permissions=listOf("script.run")
            ).also {it.validate()}
            return PluginRow(spec,Installed("a".repeat(64),enabled=enabled),me.rerere.mod.runtime.Identity(id,"b".repeat(64)))
        }
        val state=LibraryState(listOf(row("broken","Bad\uE000name"),row("valid","Good"),row("disabled","Off",false)),
            activeToolOwners=setOf("broken","valid","disabled"))
        assertEquals(listOf(Mention("plugin","valid","Good")),state.pluginMentions())
        assertTrue(state.copy(paused=true).pluginMentions().isEmpty())
    }

    @Test fun mixedAndRemovedTags() {
        val refs=InlineRefs();val f=TextFieldState("＃")
        refs.insert(f,TextRange(0,1),ref)
        f.edit { append("＄");selection=TextRange(length) }
        refs.insert(f,TextRange(1,2),Mention("skill","doc","Document"))
        val raw=f.text.toString()
        assertEquals(setOf("plugin:fish","skill:doc"),refs.ids(raw))
        val (text,data)=refs.export(raw)
        val other=InlineRefs();val restored=other.restore(text,data)
        assertEquals(refs.ids(raw),other.ids(restored))
        assertEquals(setOf("skill:doc"),other.ids(restored.drop(1)))
        assertTrue(other.ids(other.plain(restored)).isEmpty())
    }
}
