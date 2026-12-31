package me.rerere.mod

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import me.rerere.mod.plugins.Kind

/** Stable IDs survive localization; newly introduced tabs are appended, never lost. */
fun tabOrder(defaults:List<String>, saved:List<String>) = (saved.filter { it in defaults }+defaults).distinct()
fun <T> moveTab(items:List<T>,from:Int,to:Int):List<T> {
    if(from !in items.indices || to !in items.indices || from==to) return items
    return items.toMutableList().apply { add(to,removeAt(from)) }
}

data class QuickPlugin(val id:String,val name:String,val description:String,val enabled:Boolean)
internal fun LibraryState.quickRows() = rows.map { row ->
    QuickPlugin(row.spec.id,row.spec.name,row.spec.description.orEmpty(),!paused && row.version.enabled)
}
class QuickPanel(val items:List<QuickPlugin>,val toggle:(String,Boolean)->Unit)

@Composable
fun rememberQuickPlugins():QuickPanel {
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val lib by produceState<PluginLibrary?>(null,app) {
        value=withContext(Dispatchers.IO) { runCatching { Libraries.get(app).also { it.load() } }.getOrNull() }
    }
    val library=lib ?: return QuickPanel(emptyList()){_,_->}
    val state by library.state.collectAsState()
    return QuickPanel(state.quickRows()) { id,enabled ->
        scope.launch {
            if (library.state.value.paused) {
                android.widget.Toast.makeText(app,R.string.mod_quick_paused,android.widget.Toast.LENGTH_SHORT).show()
            } else try {
                withContext(Dispatchers.IO) { library.toggle(id,enabled) }
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
              catch(_:Exception) {android.widget.Toast.makeText(app,R.string.mod_invalid,android.widget.Toast.LENGTH_SHORT).show()}
        }
    }
}

/** Applied only to the chat panel. Ordinary horizontal scroll remains the default. */
@Composable
fun Modifier.reorderExtension(index:Int,count:Int,onMove:(Int,Int)->Unit,onReset:()->Unit):Modifier {
    val latest by rememberUpdatedState(onMove)
    val reset by rememberUpdatedState(onReset)
    val direction=if(LocalLayoutDirection.current==LayoutDirection.Rtl) -1 else 1
    var distance by remember { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf(false) }
    return zIndex(if(active) 1f else 0f).pointerInput(index,count,direction) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            // A real long press owns the UP before the inner clickable handles it.
            // Keep pointer coordinates outside the moving graphics layer.
            active = true
            distance = 0f
            var moved = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != press.id || change.isConsumed) break
                    val offset = change.position - down.position
                    if (offset.getDistance() >= viewConfiguration.touchSlop) moved = true
                    distance = offset.x
                    val up = change.changedToUpIgnoreConsumed()
                    change.consume()
                    if (up) {
                        val steps = kotlin.math.round(distance * direction / size.width.coerceAtLeast(1)).toInt()
                        val target = (index + steps).coerceIn(0,count-1)
                        if (!moved) reset() else if (target != index) latest(index,target)
                        break
                    }
                    if (!change.pressed) break
                }
            } finally {
                active = false
                distance = 0f
            }
        }
    }.graphicsLayer {
        translationX = distance
        scaleX = if (active) 1.05f else 1f
        scaleY = scaleX
    }
}

@Composable
fun ModeSelectors(skill:String,plugin:String,onChange:(String,String)->Unit) {
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
        for (isSkill in listOf(true,false)) {
            var open by remember { mutableStateOf(false) }
            val current=UsageMode.read(if(isSkill) skill else plugin)
            val labels=listOf(R.string.mod_auto,R.string.mod_manual,R.string.mod_mixed,R.string.mod_disabled)
            androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                androidx.compose.material3.TextButton(onClick={open=true}) {
                    val title=androidx.compose.ui.res.stringResource(if(isSkill) R.string.mod_skills else R.string.mod_plugins)
                    androidx.compose.material3.Text(title+" · "+androidx.compose.ui.res.stringResource(labels[current.ordinal]))
                }
                androidx.compose.material3.DropdownMenu(expanded=open,onDismissRequest={open=false}) {
                    UsageMode.entries.forEach { mode ->
                        androidx.compose.material3.DropdownMenuItem(text={androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(labels[mode.ordinal]))},onClick={
                            open=false
                            if(isSkill) onChange(mode.name,plugin) else onChange(skill,mode.name)
                        })
                    }
                }
            }
        }
    }
}
