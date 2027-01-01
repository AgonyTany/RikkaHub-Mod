package me.rerere.mod.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import java.security.MessageDigest

fun interface CallAdapter { suspend fun invoke(entry: Registration, json: String): Outcome }
data class ToolDescriptor(val entry: Registration, val wireName: String, val description: String)

/** Immutable identity and version from the registered runtime session, not a permission. */
data class ApprovalVersion(val identity: Identity, val version: String)

/** Immutable selection per turn. Current-session checks are repeated inside ScriptRuntime. */
class ExtensionPlan(
    catalog: Catalog,
    val scope: CallScope,
    selected: Set<String>,
    approvalVersions: Map<Registration,ApprovalVersion>,
    private val adapter: CallAdapter,
) {
    constructor(catalog: Catalog, scope: CallScope, selected: Set<String>, adapter: CallAdapter) :
        this(catalog,scope,selected,emptyMap(),adapter)

    private val versions = approvalVersions.toMap()
    private val entries = catalog.entries.filter { it.id in selected }.distinctBy { it.id }
        .sortedWith(compareByDescending<Registration> { it.spec.priority }.thenBy { it.id })
    private val names = catalog.plugins.associate { it.manifest.id to it.manifest.name }
    fun entries(kind: Kind) = entries.filter { it.spec.kind == kind }
    fun approvalVersion(entry: Registration): ApprovalVersion? =
        versions[entry]?.takeIf { entry in entries && it.identity.id == entry.owner }
    fun slot(slot: UiSlot) = entries(Kind.UI).filter { it.spec.slot == slot }
    // Names depend only on this immutable turn snapshot, not on the native tool list.
    // The collision filter still runs on every call; never expose the cached list itself.
    private val toolDescriptors by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        val hex = "0123456789abcdef"
        entries(Kind.CHAT_TOOL).map { item ->
            val bytes = digest.digest(item.id.toByteArray())
            val name = buildString(31) {
                append("plugin_")
                for (i in 0 until 12) {
                    val octet = bytes[i].toInt() and 0xff
                    append(hex[octet ushr 4]); append(hex[octet and 15])
                }
            }
            ToolDescriptor(item,name,item.spec.description ?: names[item.owner].orEmpty())
        }
    }
    fun tools(native: Set<String>): List<ToolDescriptor> {
        val seen = native.toMutableSet()
        return toolDescriptors.filter { seen.add(it.wireName) }
    }
    suspend fun run(entry: Registration, body: String): Outcome {
        if (entry !in entries) return failure(Fault.DENIED)
        return try { adapter.invoke(entry,body) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure(Fault.WORKER) }
    }
    suspend fun transform(point: HookPoint, text: String): String {
        val hooks = entries.filter { it.spec.hook == point && it.spec.kind == Kind.HOOK }
        if (hooks.isEmpty() || text.isBlank() || text.length > MAX_INPUT) return text
        return withTimeoutOrNull(8000L) {
            var value = text
            for (hook in hooks) {
                val response = run(hook,JsonPrimitive(value).toString()) as? Outcome.Success ?: continue
                if (response.json.length > MAX_OUTPUT) continue
                val candidate = try { Json.parseToJsonElement(response.json) as? JsonPrimitive }
                    catch (_: IllegalArgumentException) { null }
                if (candidate != null && candidate.isString && candidate.content.isNotBlank()) value = candidate.content
            }
            value
        } ?: text
    }
}
