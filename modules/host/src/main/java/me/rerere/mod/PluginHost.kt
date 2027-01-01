package me.rerere.mod

import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*

/** No startup work; the trusted host owns one registry per process. */
object PluginHost {
    @Volatile private var worker: me.rerere.mod.runtime.ScriptRuntime? = null
    @Synchronized fun scripts(context: android.content.Context): me.rerere.mod.runtime.ScriptRuntime =
        worker ?: me.rerere.mod.runtime.ScriptRuntime(context.applicationContext, registry).also { worker = it }
    val registry: PluginRegistry by lazy { PluginRegistry() }

    suspend fun ready(context:android.content.Context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if(java.io.File(context.filesDir,"plugins/index.json").isFile) {
                try { Libraries.get(context).load() } catch (_:Exception) { /* broken index must not block ordinary chat */ }
            }
        }
    }
    internal fun bridge(scope: CallScope, ports: Map<Port,NativeAdapter>) =
        worker?.let { NativeBridge(it,scope,ports,PluginApprovals) }

    fun availableToolOwners() = registry.catalog().chatTools().mapTo(linkedSetOf()) { it.owner }

    /** Only active hooks are automatic at this layer. Tool selection is explicit. */
    fun plan(scope: CallScope, selected: Set<String> = emptySet(), enabledOwners: Set<String> = emptySet()): ExtensionPlan? {
        val runtime = worker ?: return null
        val snapshot = registry.catalog()
        val versions = snapshot.chatTools().mapNotNull { entry ->
            runtime.approvalVersion(entry)?.let { entry to it }
        }.toMap()
        val ids = snapshot.entries.filter { it.spec.kind == Kind.HOOK || it.id in selected || (it.spec.kind == Kind.CHAT_TOOL && it.owner in enabledOwners) }
            .filter { it.spec.kind != Kind.CHAT_TOOL || it in versions }.map { it.id }.toSet()
        if (ids.isEmpty()) return null
        return ExtensionPlan(snapshot,scope,ids,versions) { entry, json -> runtime.invoke(entry,json,approval=PluginApprovals) }
    }
}
