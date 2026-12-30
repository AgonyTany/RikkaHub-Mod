package me.rerere.mod

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.mod.runtime.*
import java.util.concurrent.atomic.AtomicInteger

internal class Question(val actor:Identity,val access:Access) {
    val answer=CompletableDeferred<Boolean>()
}
internal object PluginApprovals: Approval {
    val open=MutableStateFlow<Question?>(null)
    val attached=AtomicInteger()
    private val queue=Mutex()
    override suspend fun ask(subject:Identity,access:Access):Boolean = withTimeoutOrNull(60000L) {
        queue.withLock {
            if (attached.get()==0) return@withLock false
            val question=Question(subject,access)
            open.value=question
            try { question.answer.await() } finally { open.compareAndSet(question,null) }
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
        AlertDialog(onDismissRequest={q.answer.complete(false)},title={Text(stringResource(R.string.mod_permissions))},
            text={ Text("${q.actor.id}\n${q.access.key}\n${q.actor.digest.take(12)}") },
            confirmButton={ TextButton(onClick={q.answer.complete(true)},modifier=Modifier.testTag("grantOnce")) { Text(stringResource(R.string.mod_once)) } },
            dismissButton={ TextButton(onClick={q.answer.complete(false)},modifier=Modifier.testTag("rejectOnce")) { Text(stringResource(R.string.mod_cancel)) } })
    }
}
