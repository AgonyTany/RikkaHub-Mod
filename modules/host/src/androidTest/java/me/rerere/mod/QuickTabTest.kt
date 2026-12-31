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
    @Test fun narrowModeSelectorsLocalizedAndIndependent() {
        val app=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val zh=app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration).apply {
            setLocale(java.util.Locale.SIMPLIFIED_CHINESE)
        })
        assertEquals("技能",zh.getString(R.string.mod_skills))
        var skill by mutableStateOf("MIXED")
        var plugin by mutableStateOf("MIXED")
        val skills=app.getString(R.string.mod_skills)
        val plugins=app.getString(R.string.mod_plugins)
        val mixed=app.getString(R.string.mod_mixed)
        val manual=app.getString(R.string.mod_manual)
        ui.setContent {
            val density=androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density,1.5f)) {
                MaterialTheme {
                    Box(Modifier.width(260.dp)) {ModeSelectors(skill,plugin){s,p->skill=s;plugin=p}}
                }
            }
        }
        ui.onNodeWithText("$skills · $mixed").assertIsDisplayed().performClick()
        ui.onNodeWithText(manual).performClick()
        ui.onNodeWithText("$skills · $manual").assertIsDisplayed()
        ui.onNodeWithText("$plugins · $mixed").assertIsDisplayed()
        ui.runOnIdle {assertEquals("MANUAL",skill);assertEquals("MIXED",plugin)}
    }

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
