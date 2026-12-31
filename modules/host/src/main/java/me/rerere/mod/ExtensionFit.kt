@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package me.rerere.mod

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Link01

/** Presentation only: the original stable mention and its selection are never rewritten. */
@Composable
fun MentionCandidateRow(ref:Mention,onClick:()->Unit) {
    val compatible=ref.type=="skill" && CompatibleSkills.recognizes(ref.id)
    val separator=if(compatible) ref.name.indexOf(" · ") else -1
    val title=if(separator>=0) ref.name.substring(0,separator) else ref.name
    val detail=when {
        separator>=0 -> ref.name.substring(separator+3)
        compatible || ref.type=="plugin" -> ref.id
        else -> null
    }
    Surface(onClick=onClick,modifier=Modifier.fillMaxWidth().testTag("mention-choice:${ref.key}"),color=androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            MentionIcon(ref,Modifier.size(18.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                // Both identity fields occupy the available column width, while their glyphs wrap
                // naturally and align at start. This also keeps Compose 1.13.1's reconstructed
                // semantics paragraph width consistent with the measured text width.
                Text(title,modifier=Modifier.fillMaxWidth().testTag("mention-title:${ref.key}"),style=MaterialTheme.typography.bodyMedium)
                if(detail!=null) Text(detail,modifier=Modifier.fillMaxWidth().testTag("mention-detail:${ref.key}"),
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Match the native extension empty state; only the plugin tab gains a bounded scroll container. */
@Composable
fun PluginEmptyPanel(message:String,buttonText:String,onAction:()->Unit) {
    Column(Modifier.fillMaxSize().testTag("plugin-empty-panel").verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(16.dp,Alignment.CenterVertically)) {
        Box(Modifier.size(96.dp).background(MaterialTheme.colorScheme.primaryContainer,MaterialShapes.Cookie9Sided.toShape()),
            contentAlignment=Alignment.Center) {
            Icon(PluginIcon,contentDescription=null,modifier=Modifier.size(40.dp),tint=MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(message,style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=TextAlign.Center)
        FilledTonalButton(onClick=onAction,modifier=Modifier.testTag("plugin-empty-manage")) {
            Icon(HugeIcons.Link01,contentDescription=null,modifier=Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(buttonText)
        }
    }
}
