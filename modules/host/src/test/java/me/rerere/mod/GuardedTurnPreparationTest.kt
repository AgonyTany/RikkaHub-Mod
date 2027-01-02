package me.rerere.mod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.mod.plugins.Catalog
import me.rerere.mod.plugins.Contribution
import me.rerere.mod.plugins.Invocation
import me.rerere.mod.plugins.Kind
import me.rerere.mod.plugins.Registration
import me.rerere.mod.runtime.CallScope
import me.rerere.mod.runtime.ExtensionPlan
import me.rerere.mod.runtime.Outcome
import org.junit.Assert.*
import org.junit.Test

/** Pure metadata and literal callbacks only. No real plugin, tool, service or runtime is started. */
class GuardedTurnPreparationTest {
    private fun dispatch(skills: Set<String> = emptySet(), owners: Set<String> = emptySet()) =
        TurnDispatch.resolve(TurnTags(skills, owners, "ordinary local input"),
            UsageMode.MANUAL, UsageMode.MANUAL, emptySet(), emptySet())

    @Test fun changedInputDuringSuspendedLocalFixtureStopsBeforeSecondPreparation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var current = true
        val loaded = mutableListOf<String>()
        launch { started.await(); current = false; finished.complete(Unit) }
        val result = runCatching {
            dispatch(skills = linkedSetOf("first", "second")).prepare(null, true,
                verifyInput = { check(current) { "Selected input changed" } }) { id ->
                loaded += id
                if (id == "first") { started.complete(Unit); finished.await() }
                "literal harmless skill metadata"
            }
        }
        assertEquals(listOf("first"), loaded)
        assertEquals("Selected input changed", result.exceptionOrNull()?.message)
    }

    @Test fun changedInputDuringFirstAdmittedInertCallbackStopsBeforeNextBoundary() = runBlocking {
        val entries = listOf("fixture.first", "fixture.second").map {
            Registration(it, Contribution("main", Kind.CHAT_TOOL, Invocation.DIRECT), 1)
        }
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var current = true
        val reached = mutableListOf<String>()
        launch { started.await(); current = false; finished.complete(Unit) }
        val plan = ExtensionPlan(Catalog(emptyList(), entries), CallScope("fixture","local",null),
            entries.map { it.id }.toSet()) { entry, _ ->
            reached += entry.owner
            if (entry.owner == "fixture.first") {
                started.complete(Unit); finished.await()
                Outcome.Success("\"literal result from already admitted fixture\"")
            } else throw AssertionError("Inert next-boundary marker; no actual action")
        }
        val result = runCatching {
            dispatch(owners = linkedSetOf("fixture.first", "fixture.second")).prepare(plan, true,
                verifyInput = { check(current) { "Selected input changed" } }) { error("No skill fixture") }
        }
        assertEquals(listOf("fixture.first"), reached)
        assertEquals("Selected input changed", result.exceptionOrNull()?.message)
    }

    @Test fun unchangedPreparationPreservesLiteralResultsAndDefaultOrdinaryCall() = runBlocking {
        val user = UIMessage.user("ordinary fixture")
        val entry = Registration("fixture.notes", Contribution("main", Kind.CHAT_TOOL, Invocation.DIRECT), 1)
        var reached = 0
        val plan = ExtensionPlan(Catalog(emptyList(), listOf(entry)), CallScope("fixture","local",null), setOf(entry.id)) { _, _ ->
            reached++
            Outcome.Success("\"local metadata result\"")
        }
        val task = dispatch(skills = setOf("fixture_text"), owners = setOf(entry.owner))
        val guarded = task.prepare(plan, true, sourceUserMessageId = user.id, verifyInput = {}) {
            "literal local skill"
        }
        val ordinary = task.prepare(plan, true, sourceUserMessageId = user.id) { "literal local skill" }
        val message = UIMessage.assistant("done")
        assertEquals(2, reached)
        assertEquals(setOf(entry.id), guarded.completed)
        assertEquals(ordinary.completed, guarded.completed)
        assertEquals(ordinary.recordDirectResults(message), guarded.recordDirectResults(message))
        val receipt = guarded.recordDirectResults(message).directPluginReceipt!!
        assertEquals(user.id, receipt.userMessageId)
        assertEquals(entry.id, receipt.results.single().entryId)
    }
}
