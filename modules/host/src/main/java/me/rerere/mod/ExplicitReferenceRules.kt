package me.rerere.mod

import me.rerere.mod.plugins.Contribution
import me.rerere.mod.plugins.Invocation
import me.rerere.mod.plugins.Kind

/** Explicit owner selection must name one primary. The ordinary SDK tool catalogue is unaffected. */
internal fun explicitPrimary(contributions: List<Contribution>): Contribution? {
    val tools = contributions.filter { it.kind == Kind.CHAT_TOOL }
    val actions = tools.filter { it.invocation == Invocation.DIRECT || it.invocation == Invocation.WORKFLOW }
    if (actions.isNotEmpty()) return actions.singleOrNull()
    val loads = tools.filter { it.invocation == Invocation.LOAD }
    return loads.singleOrNull() ?: loads.singleOrNull { it.key == "main" }
}

/** AUTO still uses its configured defaults and automatic skills; it cannot promise a $ selection. */
fun canSelectSkillReference(mode: String): Boolean = UsageMode.read(mode).allowsExplicitSkills

enum class ReferenceIssue(val messageRes: Int) {
    PLUGIN_UNAVAILABLE(R.string.mod_ref_unavailable),
    PLUGIN_PRIMARY_AMBIGUOUS(R.string.mod_ref_primary_ambiguous),
    SKILL_MODE_UNAVAILABLE(R.string.mod_ref_skill_mode),
}
