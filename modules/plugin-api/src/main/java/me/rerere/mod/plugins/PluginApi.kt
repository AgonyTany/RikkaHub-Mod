package me.rerere.mod.plugins

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Host ABI. A manifest declares capabilities, never grants itself permissions. */
const val PLUGIN_API = 1

@Serializable enum class Category { TOOL, FUNCTION, APPEARANCE }
@Serializable enum class Kind { CHAT_TOOL, SERVICE, HOOK, UI, SEARCH, PROVIDER, SKILL, MCP, COMMAND }
@Serializable enum class HookPoint { USER_TEXT, ASSISTANT_TEXT, TOOL_INPUT, TOOL_OUTPUT }
@Serializable enum class UiSlot { INPUT, PLUS, EXTENSIONS, DRAWER, SETTINGS, MESSAGE, THEME }
@Serializable enum class Invocation { LOAD, DIRECT, WORKFLOW }

@Serializable
data class Contribution(
    val key: String,
    val kind: Kind,
    val invocation: Invocation? = null,
    val priority: Int = 0,
    val hook: HookPoint? = null,
    val slot: UiSlot? = null,
    val description: String? = null,
)

@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val category: Category,
    val api: Int,
    val dependencies: Map<String, String> = emptyMap(),
    val contributions: List<Contribution> = emptyList(),
    val permissions: List<String> = emptyList(),
    val description: String? = null,
    val icon: String? = null,
) {
    fun validate() {
        require(api == PLUGIN_API) { "Incompatible plugin API: $api" }
        require(validId(id) && !id.startsWith("host.")) { "Invalid plugin id" }
        require(name.length in 1..128 && name == name.trim() && name.none { it.isISOControl() })
        require((description?.length ?: 0) <= 4096)
        require(icon == null || (icon.length <= 256 && icon.split('/').all {
            it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*"))
        })) { "Invalid local icon path" }
        versionParts(version)
        require(dependencies.size <= 64 && contributions.size <= 128 && permissions.size <= 64)
        dependencies.forEach { (dep, min) ->
            require(dep != id && validId(dep) && !dep.startsWith("host."))
            versionParts(min)
        }
        require(permissions.distinct().size == permissions.size && permissions.all(::validId))
        require(contributions.distinctBy { it.key }.size == contributions.size)
        contributions.forEach {
            require((it.kind == Kind.HOOK) == (it.hook != null))
            require((it.kind == Kind.UI) == (it.slot != null))
            require((it.description?.length ?: 0) <= 1024)
            require(validId(it.key) && it.priority in -1000..1000)
            require((it.kind == Kind.CHAT_TOOL) == (it.invocation != null)) {
                "Invocation mode belongs to explicit chat tools only"
            }
        }
    }

    companion object {
        private val identifier = Regex("[a-z][a-z0-9_-]*(?:[.][a-z0-9_-]+)*")
        private fun validId(s: String) = s.length in 1..96 && identifier.matches(s)
        private fun versionParts(s: String): List<Int> {
            require(s.matches(Regex("(?:0|[1-9][0-9]{0,8})(?:[.](?:0|[1-9][0-9]{0,8})){2}")))
            return s.split('.').map { it.toInt() }
        }
        fun meets(version: String, minimum: String): Boolean {
            val a = versionParts(version)
            val b = versionParts(minimum)
            return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } ?: true
        }
        fun parse(json: String): PluginManifest {
            require(json.length <= 65536) { "Manifest too large" }
            return Json.decodeFromString(serializer(), json).also { it.validate() }
        }
    }
}

/** Scoped adapter handle, not executable by simply reading the public catalog. */
interface Binding
interface PluginContext {
    val id: String
    fun register(key: String, binding: Binding)
    fun onDispose(cleanup: () -> Unit)
}

/** Trusted adapters only. Third-party JS never receives a host object directly. */
interface Plugin {
    fun start(context: PluginContext)
    fun stop() {}
}
