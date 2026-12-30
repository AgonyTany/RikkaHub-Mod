package me.rerere.mod

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.mod.plugins.Kind

/** Stable IDs survive localization; newly introduced tabs are appended, never lost. */
fun tabOrder(defaults:List<String>, saved:List<String>) = (saved.filter { it in defaults }+defaults).distinct()
fun <T> moveTab(items:List<T>,from:Int,to:Int):List<T> {
    if(from !in items.indices || to !in items.indices || from==to) return items
    return items.toMutableList().apply { add(to,removeAt(from)) }
}

data class QuickPlugin(val id:String,val name:String,val description:String)

@Composable
fun rememberQuickPlugins():List<QuickPlugin> {
    val app=LocalContext.current.applicationContext
    val lib by produceState<PluginLibrary?>(null,app) {
        value=withContext(Dispatchers.IO) { runCatching { Libraries.get(app).also { it.load() } }.getOrNull() }
    }
    val state=lib?.state?.collectAsState()?.value ?: return emptyList()
    if(state.paused) return emptyList()
    return remember(state) {
        state.rows.filter { row -> row.version.enabled && row.spec.contributions.any { it.kind==Kind.CHAT_TOOL } }
            .map { QuickPlugin(it.spec.id,it.spec.name,it.spec.description.orEmpty()) }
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
    return zIndex(if(active) 1f else 0f).graphicsLayer {
        translationX=distance
        scaleX=if(active) 1.05f else 1f;scaleY=scaleX
    }.pointerInput(index,count,direction) {
        detectDragGesturesAfterLongPress(
            onDragStart={ active=true;distance=0f },
            onDragCancel={ active=false;distance=0f },
            onDragEnd={
                val steps=kotlin.math.round(distance*direction/size.width.coerceAtLeast(1)).toInt()
                val target=(index+steps).coerceIn(0,count-1)
                if(target!=index) latest(index,target) else if(kotlin.math.abs(distance)<viewConfiguration.touchSlop) reset()
                active=false;distance=0f
            },
            onDrag={ change,delta -> change.consume();distance+=delta.x }
        )
    }
}
