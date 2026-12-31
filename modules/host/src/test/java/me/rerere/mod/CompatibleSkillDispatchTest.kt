package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

class CompatibleSkillDispatchTest {
    private val owner = "compat.codex.p" + "a".repeat(48)
    private val key = "skill-summarize"
    private val ref = "compat:$owner:$key"
    private val spec = PluginManifest(owner,"sample","1.0.0",Category.FUNCTION,PLUGIN_API,
        contributions=listOf(Contribution(key,Kind.SKILL)), permissions=listOf(Access.RUN.key))

    private fun installed(): PluginRegistry = PluginRegistry().apply {
        install(spec) { object : Plugin {
            override fun start(context:PluginContext) { context.register(key,object : Binding {}) }
        } }
    }

    @Test fun onlyEnabledSkillsAppearAndNeverAsHashTools() {
        val registry=installed()
        assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
        registry.enable(owner)
        val active=registry.catalog()
        assertEquals(ref,CompatibleSkills.mentions(active).single().id)
        assertEquals("skill",CompatibleSkills.mentions(active).single().type)
        assertTrue(active.chatTools().isEmpty())
        registry.disable(owner)
        assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
        registry.enable(owner);registry.uninstall(owner)
        assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
        var calls=0
        assertThrows(IllegalStateException::class.java) { runBlocking {
            CompatibleSkills.load(ref,registry::catalog) { calls++;Outcome.Success("\"unused\"") }
        } };assertEquals(0,calls)
    }

    @Test fun onlyExactConverterOwnerKeyAndKindAreAddressable() {
        val registry=installed();registry.enable(owner)
        val active=registry.catalog();val entry=active.entries.single()
        val other=entry.copy(owner="compat.fake.p"+"c".repeat(48))
        val wrongKey=entry.copy(spec=entry.spec.copy(key="skill-Upper"))
        val tool=entry.copy(spec=entry.spec.copy(kind=Kind.CHAT_TOOL,invocation=Invocation.LOAD))
        assertTrue(CompatibleSkills.mentions(active.copy(entries=listOf(other,wrongKey,tool))).isEmpty())
        val invalidDisplay=active.plugins.single().let {it.copy(manifest=it.manifest.copy(name="fixture\uE000"))}
        assertTrue(CompatibleSkills.mentions(active.copy(plugins=listOf(invalidDisplay))).isEmpty())
        assertEquals(1,CompatibleSkills.mentions(active).size)
        assertFalse(CompatibleSkills.recognizes("summarize"))
        assertFalse(CompatibleSkills.recognizes("$ref:extra"))
        assertFalse(CompatibleSkills.recognizes(ref.replace(".p", ".x")))
        assertTrue(CompatibleSkills.recognizes(ref.replace("codex","claude")))
        assertTrue(CompatibleSkills.recognizes(ref.replace("codex","dsh")))
        assertEquals("local",CompatibleSkills.localId("local"))
        assertEquals(ref,CompatibleSkills.localName(CompatibleSkills.localId(ref)))
        assertNotEquals(ref,CompatibleSkills.localId(ref))
    }

    @Test fun requiresPermittedBoundedPlainString() = runBlocking<Unit> {
        val registry=installed();registry.enable(owner)
        suspend fun read(out:Outcome)=CompatibleSkills.load(ref,registry::catalog) { out }
        val text="中文\nquoted \"text\""
        assertEquals(text,read(Outcome.Success(JsonPrimitive(text).toString())))
        val invalid=listOf("null","42","true","[]","{\"nativeCall\":{}}","\"   \"",JsonPrimitive("a".repeat(41*1024)).toString(),
            JsonPrimitive("山".repeat(28*1024)).toString())
        for(raw in invalid) assertThrows(IllegalArgumentException::class.java) { runBlocking { read(Outcome.Success(raw)) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { read(Outcome.Failure(Fault.DENIED)) } }
    }

    @Test fun actualPickerMetadataRoutesThroughManualSkillDispatchOnly() = runBlocking<Unit> {
        val registry=installed();registry.enable(owner)
        val item=CompatibleSkills.mentions(registry.catalog()).single()
        val editor=TextFieldState("$");val inline=InlineRefs()
        inline.insert(editor, TextRange(0,1), item)
        val message=UIMessage(role=MessageRole.USER,parts=listOf(inline.message(editor.text.toString()+" task")))
        val tags=TurnTags.read(listOf(message))
        assertEquals(setOf(ref),tags.skills);assertTrue(tags.plugins.isEmpty())
        var calls=0
        suspend fun dispatch(mode:UsageMode)=TurnDispatch.resolve(tags,mode,UsageMode.MIXED,emptySet(),emptySet())
            .prepare(null,true) { id->CompatibleSkills.load(id,registry::catalog) {
                calls++;Outcome.Success("\"static skill body\"")
            } }
        dispatch(UsageMode.OFF);assertEquals(0,calls)
        assertTrue(dispatch(UsageMode.MIXED).attach(listOf(message)).first().summaryAsText().contains("static skill body"))
        assertEquals(1,calls)
        assertTrue(TurnTags.read(listOf(UIMessage.user(item.name))).skills.isEmpty())
    }

    @Test fun disabledOrReplacedDuringCallCannotReturnOldContent() {
        val registry=installed();registry.enable(owner)
        assertThrows(IllegalStateException::class.java) { runBlocking {
            CompatibleSkills.load(ref,registry::catalog) {
                registry.disable(owner);registry.enable(owner);Outcome.Success("\"retired\"")
            }
        } }
    }
}
