package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
class InlineUiTest {
    @get:Rule val ui=createComposeRule()
    @Test fun atomicDelete() {
        val refs=InlineRefs();val state=TextFieldState("#")
        ui.setContent { MaterialTheme { InlineField(state=state,refs=refs,modifier=Modifier.fillMaxWidth().testTag("input"),shape=MaterialTheme.shapes.large,
            colors=TextFieldDefaults.colors(),placeholder={},keyboardOptions=KeyboardOptions.Default) } }
        val node=ui.onNodeWithTag("input")
        node.performClick()
        ui.runOnIdle { state.edit { selection=TextRange(1) };refs.insert(state,TextRange(0,1),Mention("plugin","fish","TinyFish")) }
        ui.waitForIdle();assertEquals("TinyFish",refs.message(state.text.toString()).text)
        node.performKeyInput { pressKey(Key.Backspace) };ui.waitForIdle()
        assertTrue(state.text.isEmpty());assertTrue(refs.ids(state.text).isEmpty())
        ui.runOnIdle { state.undoState.undo() };ui.waitForIdle()
        assertEquals(setOf("plugin:fish"),refs.ids(state.text))
        ui.runOnIdle { state.undoState.redo() };ui.waitForIdle()
        assertTrue(state.text.isEmpty())
        node.performTextInput("#TinyFish");ui.waitForIdle();assertTrue(refs.ids(state.text).isEmpty())
    }

    @Test fun inlineIconPixels() {
        val dir=java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,"skills/test-inline-icon")
        check(dir.mkdirs() || dir.isDirectory)
        val png=java.io.File(dir,"icon.png")
        try {
            val bmp=android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.GREEN)
            png.outputStream().use { check(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
            val refs=InlineRefs();val field=TextFieldState("＄")
            refs.insert(field,TextRange(0,1),Mention("skill","test-inline-icon","Skill A"))
            ui.setContent { MaterialTheme(colorScheme=darkColorScheme()) {
                InlineField(state=field,refs=refs,modifier=Modifier.fillMaxWidth().testTag("icon-input"),
                    shape=MaterialTheme.shapes.large,colors=TextFieldDefaults.colors(),placeholder={},keyboardOptions=KeyboardOptions.Default)
            } }
            val input=ui.onNodeWithTag("icon-input")
            fun green():Int {
                val image=input.captureToImage().toPixelMap();var count=0
                for(y in 0 until image.height step 2) for(x in 0 until image.width step 2) {
                    val c=image[x,y];if(c.green>0.9f && c.red<0.1f && c.blue<0.1f) count++
                }
                return count
            }
            ui.waitUntil(10000) { green()>12 }
            ui.runOnIdle { field.edit { replace(0,length,"Skill A") } }
            ui.waitForIdle();assertEquals(0,green())
        } finally { png.delete();dir.delete() }
    }

    @Test fun unavailableReferenceFeedbackPreservesEditing() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val warning=app.getString(R.string.mod_ref_unavailable)
        val ref=Mention("plugin","picker-fixture","Picker fixture")
        val refs=InlineRefs();val field=TextFieldState("#")
        refs.insert(field,TextRange(0,1),ref)
        val original=refs.message(field.text.toString())
        var availability by mutableStateOf(PluginReferenceAvailability(true,listOf(ref),setOf(ref.id)))
        ui.setContent {
            CompositionLocalProvider(LocalPluginReferenceAvailability provides availability) {
                MaterialTheme {
                    InlineField(state=field,refs=refs,modifier=Modifier.fillMaxWidth().testTag("availability-input"),
                        shape=MaterialTheme.shapes.large,colors=TextFieldDefaults.colors(),placeholder={},keyboardOptions=KeyboardOptions.Default)
                }
            }
        }
        val node=ui.onNodeWithTag("availability-input")
        val message=ui.onNodeWithText(warning,useUnmergedTree=true)
        message.assertDoesNotExist()
        node.performClick()
        ui.runOnIdle { availability=PluginReferenceAvailability(observed=true) }
        message.assertIsDisplayed()
        ui.runOnIdle { assertEquals(original,refs.message(field.text.toString())) }
        ui.runOnIdle { availability=PluginReferenceAvailability(true,listOf(ref),setOf(ref.id)) }
        message.assertDoesNotExist()
        ui.runOnIdle { assertEquals(original,refs.message(field.text.toString())) }
        ui.runOnIdle { availability=PluginReferenceAvailability(observed=true);field.edit { selection=TextRange(length) } }
        message.assertIsDisplayed()
        node.performKeyInput { pressKey(Key.Backspace) }
        ui.waitForIdle()
        message.assertDoesNotExist()
        assertTrue(field.text.isEmpty())
        ui.runOnIdle { field.undoState.undo() }
        message.assertIsDisplayed()
        ui.runOnIdle { assertEquals(original,refs.message(field.text.toString())) }
    }

}
