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
    private val ambiguousOwners:Set<String> = emptySet(),
    private val skillMode:String? = null,
) {
    internal fun issue(ref:Mention):ReferenceIssue? = when {
        ref.type=="skill" && skillMode!=null && !canSelectSkillReference(skillMode) -> ReferenceIssue.SKILL_MODE_UNAVAILABLE
        ref.type=="plugin" && observed && ref.id in ambiguousOwners -> ReferenceIssue.PLUGIN_PRIMARY_AMBIGUOUS
        ref.type=="plugin" && observed && ref.id !in owners -> ReferenceIssue.PLUGIN_UNAVAILABLE
        else -> null
    }
    fun unavailable(refs:List<Mention>):Set<String> =
        refs.filter { issue(it)!=null }.mapTo(linkedSetOf()) { it.key }
    fun issues(refs:List<Mention>):List<ReferenceIssue> = refs.mapNotNull(::issue).distinct()

    /** Match this particular snapshot; the click entry point must read current state. */
    internal fun canSelect(ref:Mention,liveOwners:Set<String>):Boolean =
        ref.type=="plugin" && ref in candidates && ref.id in liveOwners
}

internal fun LibraryState?.referenceAvailability(mode:String,skillMode:String?=null):PluginReferenceAvailability = when {
    UsageMode.read(mode)==UsageMode.OFF -> PluginReferenceAvailability(observed=true,skillMode=skillMode)
    this==null -> PluginReferenceAvailability(skillMode=skillMode)
    else -> PluginReferenceAvailability(true,pluginMentions(),selectableToolOwners(),ambiguousToolOwners(),skillMode)
}

/** Validate an ordinary new selection against the current index and the same live catalogue. */
internal fun LibraryState?.pluginReferenceIssue(ref:Mention,mode:String,catalog:Catalog):ReferenceIssue? {
    val availability=referenceAvailability(mode)
    availability.issue(ref)?.let { return it }
    val live=catalog.chatTools().filter { it.owner==ref.id }
    if (!availability.canSelect(ref,live.mapTo(linkedSetOf()) { it.owner }) ||
        catalog.plugins.none { it.state==PluginState.ACTIVE &&
            it.manifest.id==ref.id && it.manifest.name==ref.name }) return ReferenceIssue.PLUGIN_UNAVAILABLE
    if (explicitPrimary(live.map { it.spec })==null) return ReferenceIssue.PLUGIN_PRIMARY_AMBIGUOUS
    return null
}

internal fun LibraryState?.canSelectPluginReference(ref:Mention,mode:String,catalog:Catalog):Boolean =
    pluginReferenceIssue(ref,mode,catalog)==null

/** Do not use the previously drawn Compose snapshot or load a plugin to check a click. */
fun pluginReferenceIssue(ref:Mention,mode:String):ReferenceIssue? {
    val current=Libraries.current.value?.state?.value ?: return ReferenceIssue.PLUGIN_UNAVAILABLE
    return current.pluginReferenceIssue(ref,mode,PluginHost.registry.catalog())
}

fun canSelectPluginReference(ref:Mention,mode:String):Boolean = pluginReferenceIssue(ref,mode)==null

val LocalPluginReferenceAvailability=compositionLocalOf { PluginReferenceAvailability() }

/** Observe the existing library without instantiating a runtime just because a chat was opened. */
@Composable
fun rememberPluginReferenceAvailability(mode:String,skillMode:String?=null):PluginReferenceAvailability {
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
    return remember(snapshot,mode,skillMode) { snapshot.referenceAvailability(mode,skillMode) }
}
