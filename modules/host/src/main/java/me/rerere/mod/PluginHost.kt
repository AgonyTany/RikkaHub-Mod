package me.rerere.mod

import me.rerere.mod.plugins.PluginRegistry

/** No startup work; the trusted host owns one registry per process. */
object PluginHost {
    @Volatile private var worker: me.rerere.mod.runtime.ScriptRuntime? = null
    @Synchronized fun scripts(context: android.content.Context): me.rerere.mod.runtime.ScriptRuntime =
        worker ?: me.rerere.mod.runtime.ScriptRuntime(context.applicationContext, registry).also { worker = it }
    val registry: PluginRegistry by lazy { PluginRegistry() }
}
