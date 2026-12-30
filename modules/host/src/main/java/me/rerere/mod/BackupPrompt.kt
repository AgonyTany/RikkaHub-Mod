package me.rerere.mod

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import java.io.File

/** Only Keystore-wrapped secrets in noBackupFilesDir. Never put passwords in saved UI state. */
object BackupPassword {
    private fun file(app:Context) = AtomicFile(File(app.noBackupFilesDir,"mod-backup-key-v1"))
    fun load(app:Context,decrypt:(String)->String):CharArray? = runCatching {
        decrypt(file(app).readFully().decodeToString()).toCharArray().also { require(it.size in 12..1024) }
    }.getOrNull()
    fun remember(app:Context,value:CharArray,encrypt:(String)->String) {
        val data=encrypt(String(value)).toByteArray()
        val vault=file(app);val stream=vault.startWrite()
        try {stream.write(data);vault.finishWrite(stream)} catch(e:Exception){vault.failWrite(stream);throw e}
    }
    fun forget(app:Context) {file(app).delete()}
}

@Composable
fun BackupPrompt(creating:Boolean,onDismiss:()->Unit,onAccept:(CharArray,Boolean)->Unit) {
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val opts=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false)
    me.rerere.ui.components.RikkaConfirmDialog(
        show=true,title=stringResource(R.string.mod_backup_password),
        confirmText=stringResource(R.string.mod_confirm),dismissText=stringResource(R.string.mod_cancel),
        onDismiss=onDismiss,onConfirm={
            invalid=password.length !in 12..1024 || password.isBlank() || (creating && repeated!=password)
            if(!invalid) { val chars=password.toCharArray();password="";repeated="";onAccept(chars,keep) }
        }
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if(creating) R.string.mod_backup_new else R.string.mod_backup_restore))
            OutlinedTextField(password,{password=it},singleLine=true,keyboardOptions=opts,visualTransformation=PasswordVisualTransformation(),label={Text(stringResource(R.string.mod_backup_password))})
            if(creating) OutlinedTextField(repeated,{repeated=it},singleLine=true,keyboardOptions=opts,visualTransformation=PasswordVisualTransformation(),label={Text(stringResource(R.string.mod_backup_repeat))})
            if(invalid) Text(stringResource(R.string.mod_backup_invalid),color=MaterialTheme.colorScheme.error)
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(keep,{keep=it});Text(stringResource(R.string.mod_backup_keep))
            }
        }
    }
}
