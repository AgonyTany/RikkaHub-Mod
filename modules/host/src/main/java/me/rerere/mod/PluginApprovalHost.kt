package me.rerere.mod

import androidx.compose.material3.*
import androidx.compose.runtime.*
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.mod.runtime.*
import java.util.concurrent.atomic.AtomicInteger

internal class Question(val actor:Identity,val access:Access,val operation:String?) {
    val answer=CompletableDeferred<Boolean>()
}
internal object PluginApprovals: Approval {
    val open=MutableStateFlow<Question?>(null)
    val attached=AtomicInteger()
    private val queue=Mutex()
    // Always publish and clear dialog state on Android's UI looper, even for worker calls.
    private val ui by lazy { Handler(Looper.getMainLooper()).asCoroutineDispatcher("approval-ui").immediate }
    override suspend fun ask(subject:Identity,access:Access):Boolean = confirm(subject,access,null)
    suspend fun confirm(subject:Identity,access:Access,operation:String?):Boolean = withTimeoutOrNull(60000L) {
        queue.withLock {
            withContext(ui) {
                if (attached.get()==0) return@withContext false
                val question=Question(subject,access,operation)
                open.value=question
                try { question.answer.await() } finally { open.compareAndSet(question,null) }
            }
        }
    } ?: false
}

@Composable
fun PluginApprovalHost() {
    DisposableEffect(Unit) {
        PluginApprovals.attached.incrementAndGet()
        onDispose {
            if (PluginApprovals.attached.decrementAndGet()==0) PluginApprovals.open.value?.answer?.complete(false)
        }
    }
    val active by PluginApprovals.open.collectAsState()
    val q=active ?: return
    key(q) {
        me.rerere.ui.components.RikkaConfirmDialog(
            show = true,
            title = stringResource(R.string.mod_permissions),
            confirmText = stringResource(R.string.mod_once),
            dismissText = stringResource(R.string.mod_cancel),
            onConfirm = { q.answer.complete(true) },
            onDismiss = { q.answer.complete(false) },
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(q.actor.id, style=MaterialTheme.typography.titleMedium)
                Text(permissionName(q.access))
                q.operation?.let { Text(it,style=MaterialTheme.typography.bodyMedium) }
                Text("SHA-256 · ${q.actor.digest.take(12)}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun permissionName(access: Access): String = stringResource(when(access) {
    Access.RUN -> R.string.mod_access_run
    Access.STORE -> R.string.mod_access_store
    Access.CHAT -> R.string.mod_access_chat
    Access.HISTORY -> R.string.mod_access_history
    Access.FILE_READ -> R.string.mod_access_file_read
    Access.FILE_WRITE -> R.string.mod_access_file_write
    Access.NETWORK -> R.string.mod_access_network
    Access.SHELL -> R.string.mod_access_shell
    Access.MODEL -> R.string.mod_access_model
    Access.TOOLS -> R.string.mod_access_tools
    Access.MEMORY -> R.string.mod_access_memory
    Access.NOTIFY -> R.string.mod_access_notify
    Access.BACKGROUND -> R.string.mod_access_background
    Access.UI -> R.string.mod_access_ui
    Access.LAYOUT -> R.string.mod_access_layout
    Access.REQUEST -> R.string.mod_access_request
    Access.RESPONSE -> R.string.mod_access_response
    Access.HOOK -> R.string.mod_access_hook
    Access.SETTINGS -> R.string.mod_access_settings
    Access.SERVICE -> R.string.mod_access_service
})
