package me.rerere.mod

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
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
        ui.setContent { MaterialTheme { TextField(state=state,modifier=Modifier.testTag("input"),inputTransformation=refs.guard,outputTransformation=refs.display(MaterialTheme.colorScheme.primary)) } }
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
}
