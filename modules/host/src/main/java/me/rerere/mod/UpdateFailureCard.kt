package me.rerere.mod

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01

@Composable
fun UpdateFailureCard(
    title:String,
    detail:String,
    close:String,
    retryLabel:String?=null,
    retryAction:(()->Unit)?=null,
    dismiss:()->Unit,
) {
    Card {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.error)
                IconButton(onClick=dismiss,modifier=Modifier.testTag("dismiss-update-error")) {
                    Icon(HugeIcons.Cancel01,contentDescription=close,modifier=Modifier.size(18.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(detail,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.error)
            if (retryLabel != null && retryAction != null) {
                TextButton(onClick=retryAction,modifier=Modifier.align(Alignment.End).testTag("retry-update-error")) {
                    Text(retryLabel)
                }
            }
        }
    }
}
