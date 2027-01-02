package me.rerere.mod

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InlineField(
    state: TextFieldState, refs: InlineRefs?, modifier: Modifier, shape: Shape,
    colors: TextFieldColors, placeholder: @Composable () -> Unit,
    keyboardOptions: KeyboardOptions, onKeyboardAction: KeyboardActionHandler? = null,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.Default,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
) {
    if (refs == null) {
        TextField(state=state,modifier=modifier,shape=shape,colors=colors,placeholder=placeholder,
            keyboardOptions=keyboardOptions,onKeyboardAction=onKeyboardAction,lineLimits=lineLimits,
            leadingIcon=leadingIcon,trailingIcon=trailingIcon)
        return
    }
    // One stable editor for the entire session; loading an optional icon must not drop IME focus.
    val tags by remember(state,refs) { derivedStateOf { refs.active(state.text) } }
    val availability=LocalPluginReferenceAvailability.current
    val unavailable=availability.unavailable(tags)
    val issues=availability.issues(tags)
    val images=mutableMapOf<String,ImageBitmap>()
    tags.filterNot { it.key in unavailable }.forEach { ref -> key(ref.key) {
        rememberMentionBitmap(ref)?.let { images[ref.key]=it.asImageBitmap() }
    } }
    val tint=MaterialTheme.colorScheme.primary
    val warningTint=MaterialTheme.colorScheme.error
    val iconKeys=images.keys.toSet()
    val output=remember(refs,tint,iconKeys,unavailable,warningTint) {
        refs.display(tint,iconKeys,unavailable,warningTint)
    }
    val warning:(@Composable ()->Unit)?=if(issues.isEmpty()) null else {
        { androidx.compose.foundation.layout.Column {
            issues.forEach { issue -> Text(stringResource(issue.messageRes),color=warningTint) }
        } }
    }
    val source=remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val scroll=rememberScrollState()
    val latest=remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    val decoration=TextFieldDefaults.decorator(state=state,enabled=true,lineLimits=lineLimits,
        outputTransformation=output,interactionSource=source,placeholder=placeholder,
        leadingIcon=leadingIcon,trailingIcon=trailingIcon,supportingText=warning,colors=colors,
        container={TextFieldDefaults.Container(enabled=true,isError=false,interactionSource=source,colors=colors,shape=shape)})
    val style=LocalTextStyle.current
    val color=style.color.takeOrElse { if(focused) colors.focusedTextColor else colors.unfocusedTextColor }
    BasicTextField(state=state,modifier=modifier.defaultMinSize(TextFieldDefaults.MinWidth,TextFieldDefaults.MinHeight),
        textStyle=style.copy(color=color),cursorBrush=SolidColor(colors.cursorColor),
        keyboardOptions=keyboardOptions,onKeyboardAction=onKeyboardAction,lineLimits=lineLimits,
        inputTransformation=refs.guard,outputTransformation=output,interactionSource=source,
        scrollState=scroll,onTextLayout={ latest.value=it },
        decorator=TextFieldDecorator { inner ->
            decoration.Decoration {
                Box(Modifier.drawWithContent {
                    drawContent()
                    if(images.isEmpty()) return@drawWithContent
                    val layout=latest.value?.invoke() ?: return@drawWithContent
                    val text=layout.layoutInput.text.text
                    clipRect {
                        for ((i,id) in refs.iconOffsets(state.text,images.keys)) {
                            if(text.getOrNull(i)!='\u3000') continue
                            val rect=layout.getBoundingBox(i)
                            val side=minOf(rect.width,rect.height).roundToInt()
                            if(side<=0) continue
                            val pos=IntOffset(rect.left.roundToInt(),(rect.center.y-side/2f).roundToInt()-scroll.value)
                            drawImage(images.getValue(id),dstOffset=pos,dstSize=IntSize(side,side))
                        }
                    }
                }) { inner() }
            }
        })
}
