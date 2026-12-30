package me.rerere.mod

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule

class QuickTabTest {
    @get:Rule val ui=createComposeRule()
    @Test fun longPressMovesWithoutStealingTap() {
        var target=-1;var tapped=false;var reset=false
        ui.setContent { MaterialTheme {
            Button(onClick={tapped=true},modifier=Modifier.width(96.dp).testTag("chip").reorderExtension(0,5,{_,to->target=to},{reset=true})) {Text("Test")}
        } }
        val chip=ui.onNodeWithTag("chip")
        chip.performTouchInput { click() };ui.waitForIdle();assertTrue(tapped);assertEquals(-1,target);tapped=false
        chip.performTouchInput { down(center);advanceEventTime(850);moveBy(Offset(width.toFloat(),0f));up() }
        ui.waitForIdle();assertEquals(1,target);assertFalse(reset);assertFalse(tapped)
        chip.performTouchInput { longClick() };ui.waitForIdle();assertTrue(reset);assertFalse(tapped);assertEquals(1,target)
    }
}
