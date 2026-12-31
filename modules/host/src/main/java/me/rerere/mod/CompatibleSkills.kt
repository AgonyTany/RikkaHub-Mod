package me.rerere.mod

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.mod.plugins.Catalog
import me.rerere.mod.plugins.Kind
import me.rerere.mod.plugins.PluginState
import me.rerere.mod.plugins.Registration
import me.rerere.mod.runtime.Outcome

/** Manual $ references to converted static skills; neither a native port nor a chat tool. */
object CompatibleSkills {
    private val ownerPattern = Regex("compat\\.(codex|claude|dsh)\\.p[0-9a-f]{48}")
    private val keyPattern = Regex("skill-[a-z0-9]+(?:-[a-z0-9]+)*")
    private const val PREFIX = "compat:"
    // Local display names already reject control characters (Mention). Escaping only a
    // literal local name that exactly collides preserves both picker entries and dispatch paths.
    private const val LOCAL = "\u001flocal:"
    private const val MAX_LITERAL = 40 * 1024

    fun recognizes(id: String): Boolean {
        if (!id.startsWith(PREFIX) || id.length > 160) return false
        val owner = id.substringAfter(':').substringBefore(':')
        val key = id.removePrefix("$PREFIX$owner:")
        return ownerPattern.matches(owner) && key.length in 7..70 && keyPattern.matches(key)
    }

    fun localId(name: String) = if (recognizes(name)) LOCAL + name else name
    fun localName(id: String) = if (id.startsWith(LOCAL) && recognizes(id.removePrefix(LOCAL))) id.removePrefix(LOCAL) else id

    internal fun mentions(catalog: Catalog): List<Mention> {
        val active = catalog.plugins.filter { it.state == PluginState.ACTIVE }.associateBy { it.manifest.id }
        return catalog.entries.mapNotNull { entry ->
            val id = PREFIX + entry.id
            val name = active[entry.owner]?.manifest?.name ?: return@mapNotNull null
            if (entry.spec.kind != Kind.SKILL || !recognizes(id) || !CompatiblePackage.validName(name)) return@mapNotNull null
            val family = entry.owner.substringAfter('.').substringBefore('.')
            runCatching { Mention("skill", id, "${entry.spec.key.removePrefix("skill-")} · $family/$name") }.getOrNull()
        }
    }

    suspend fun candidates(context: Context): List<Mention> {
        PluginHost.ready(context)
        return mentions(PluginHost.registry.catalog())
    }

    suspend fun load(context: Context, id: String): String {
        PluginHost.ready(context)
        return load(id, PluginHost.registry::catalog) { entry ->
            // No user text, files, native callbacks or tool access go to this handler.
            PluginHost.scripts(context).invoke(entry, "{}", approval = PluginApprovals)
        }
    }

    internal suspend fun load(id: String, snapshot: () -> Catalog, invoke: suspend (Registration) -> Outcome): String {
        require(recognizes(id)) { "Invalid compatible skill reference" }
        val entryId = id.removePrefix(PREFIX)
        fun current() = snapshot().entries.singleOrNull { it.spec.kind == Kind.SKILL && it.id == entryId }
        val entry = checkNotNull(current()) { "Skill unavailable: $id" }
        val raw = when (val result = invoke(entry)) {
            is Outcome.Success -> result.json
            is Outcome.Failure -> error("Skill unavailable: $id (${result.reason})")
        }
        // Compare the registry generation, not just the owner/key, after any approval/worker suspension.
        check(current() == entry) { "Skill changed: $id" }
        require(raw.length in 2..MAX_LITERAL && raw.first() == '"' && raw.last() == '"') { "Invalid skill text: $id" }
        val value = Json.parseToJsonElement(raw) as? JsonPrimitive
        require(value != null && value.isString && value.content.isNotBlank() && value.content.toByteArray().size <= 80 * 1024) {
            "Invalid skill text: $id"
        }
        return value.content
    }
}
