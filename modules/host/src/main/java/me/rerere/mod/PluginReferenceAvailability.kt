package me.rerere.mod

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import me.rerere.mod.plugins.Catalog
import me.rerere.mod.plugins.PluginState

/** Picker/editor presentation only. The registry and turn dispatcher still authorize execution. */
@ConsistentCopyVisibility
data class PluginReferenceAvailability internal constructor(
    val observed:Boolean=false,
    val candidates:List<Mention> = emptyList(),
    private val owners:Set<String> = emptySet(),
) {
    fun unavailable(refs:List<Mention>):Set<String> =
        if(!observed) emptySet() else refs.asSequence()
            .filter { it.type=="plugin" && it.id !in owners }.map { it.key }.toSet()

    /** Match this particular snapshot; the click entry point must read current state. */
    internal fun canSelect(ref:Mention,liveOwners:Set<String>):Boolean =
        ref.type=="plugin" && ref in candidates && ref.id in liveOwners
}

internal fun LibraryState?.referenceAvailability(mode:String):PluginReferenceAvailability = when {
    UsageMode.read(mode)==UsageMode.OFF -> PluginReferenceAvailability(observed=true)
    this==null -> PluginReferenceAvailability()
    else -> PluginReferenceAvailability(true,pluginMentions(),selectableToolOwners())
}

/** Validate an ordinary new selection against the current index and the same live catalogue. */
internal fun LibraryState?.canSelectPluginReference(ref:Mention,mode:String,catalog:Catalog):Boolean {
    val liveOwners=catalog.chatTools().mapTo(linkedSetOf()) { it.owner }
    return referenceAvailability(mode).canSelect(ref,liveOwners) &&
        catalog.plugins.any { it.state==PluginState.ACTIVE &&
            it.manifest.id==ref.id && it.manifest.name==ref.name }
}

/** Do not use the previously drawn Compose snapshot or load a plugin to check a click. */
fun canSelectPluginReference(ref:Mention,mode:String):Boolean {
    val current=Libraries.current.value?.state?.value ?: return false
    return current.canSelectPluginReference(ref,mode,PluginHost.registry.catalog())
}

val LocalPluginReferenceAvailability=compositionLocalOf { PluginReferenceAvailability() }

/** Observe the existing library without instantiating a runtime just because a chat was opened. */
@Composable
fun rememberPluginReferenceAvailability(mode:String):PluginReferenceAvailability {
    val app=LocalContext.current.applicationContext
    val snapshot by produceState<LibraryState?>(null,app) {
        PluginHost.ready(app)
        // Opening the plugin/quick-extension panel, or normal startup, can initialize the
        // library later. Observe that singleton as well as all subsequent library mutations.
        Libraries.current.collectLatest { lib ->
            if(lib==null) value=LibraryState()
            else lib.state.collect { value=it }
        }
    }
    return remember(snapshot,mode) { snapshot.referenceAvailability(mode) }
}
