package me.rerere.mod

import me.rerere.mod.plugins.PluginRegistry

/** No startup work; the trusted host owns one registry per process. */
object PluginHost {
    val registry: PluginRegistry by lazy { PluginRegistry() }
}
