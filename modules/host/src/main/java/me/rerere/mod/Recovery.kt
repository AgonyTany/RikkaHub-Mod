package me.rerere.mod

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

object Recovery {
    private fun marker(context:android.content.Context)=File(context.noBackupFilesDir,"plugin-recovery-v1")
    fun blocked(context:android.content.Context)=marker(context).exists()
    fun freeze(context:android.content.Context) {
        val f=marker(context)
        check(f.createNewFile() || f.isFile)
    }
    internal fun release(context:android.content.Context) {
        val f=marker(context);check(!f.exists() || f.delete())
    }
    internal fun resume(context:android.content.Context,lib:PluginLibrary) {
        lib.pause(false)
        try { release(context) } catch(e:Exception) { lib.pause(true);throw e }
    }
}

@Composable
fun RescuePanel() {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<PluginRow>>(emptyList()) }
    var problem by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var needsPolicyRepair by remember { mutableStateOf(false) }
    var confirmPolicyRepair by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun run(action:(PluginLibrary)->Unit) {
        if (busy) return
        busy=true
        scope.launch {
            try {
                val restored=withContext(Dispatchers.IO) {
                    Recovery.freeze(context)
                    val lib=Libraries.get(context)
                    lib.emergencyPause();action(lib)
                    lib.state.value.rows to !lib.runtime.permissions.isHealthy()
                }
                rows=restored.first;needsPolicyRepair=restored.second
                problem=false
            } catch(e:CancellationException) { throw e } catch(_:Exception) {problem=true}
            finally { busy=false }
        }
    }
    OutlinedButton(onClick={open=true;run{}},modifier=Modifier.fillMaxWidth(),enabled=!busy) {Text(stringResource(R.string.mod_safe_plugins))}
    if(open) me.rerere.ui.components.RikkaConfirmDialog(
        show=true,title=stringResource(R.string.mod_safe_plugins),confirmText=stringResource(R.string.mod_close),
        dismissText=stringResource(R.string.mod_cancel),onConfirm={open=false},onDismiss={open=false}
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(if(problem) R.string.mod_unsafe else R.string.mod_safe_desc))
            if(needsPolicyRepair) TextButton(enabled=!busy,onClick={confirmPolicyRepair=true}) {
                Text(stringResource(R.string.mod_policy_recover))
            }
            rows.forEach { row ->
                Text(row.spec.name+" · "+row.spec.version,style=MaterialTheme.typography.titleMedium)
                row.version.fault?.let { Text(stringResource(R.string.mod_suspended)+" · "+it.name,color=MaterialTheme.colorScheme.error) }
                Row {
                    if(row.version.enabled) TextButton(enabled=!busy,onClick={run {it.disableForRecovery(row.spec.id)}}) { Text(stringResource(R.string.mod_disabled)) }
                    if(row.version.previous!=null) TextButton(enabled=!busy,onClick={pending=row.spec.id}) {Text(stringResource(R.string.mod_rollback))}
                }
            }
        }
    }
    if(confirmPolicyRepair) PolicyRecoveryConfirmation(
        confirm={confirmPolicyRepair=false;run { it.recoverPermissions() }},
        dismiss={confirmPolicyRepair=false}
    )
    pending?.let { id ->
        me.rerere.ui.components.RikkaConfirmDialog(true,stringResource(R.string.mod_rollback),stringResource(R.string.mod_confirm),stringResource(R.string.mod_cancel),
            onConfirm={pending=null;run {it.rollback(id)}},onDismiss={pending=null}) {Text(stringResource(R.string.mod_rollback_msg))}
    }
}


@Composable
internal fun PolicyRecoveryConfirmation(confirm:()->Unit,dismiss:()->Unit) {
    me.rerere.ui.components.RikkaConfirmDialog(true,stringResource(R.string.mod_policy_recover),
        stringResource(R.string.mod_confirm),stringResource(R.string.mod_cancel),
        onConfirm=confirm,onDismiss=dismiss) { Text(stringResource(R.string.mod_policy_recover_desc)) }
}
