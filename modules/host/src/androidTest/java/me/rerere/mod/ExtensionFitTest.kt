package me.rerere.mod

import android.util.Log
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic constrained viewports in the real Android Compose runtime. */
class ExtensionFitTest {
    @get:Rule val ui=createComposeRule()

    private fun assertWrapped(tag:String,role:String) {
        // A layout can report no overflow yet still be clipped by the scrolling parent.
        // Bring each identity-bearing child into view individually before comparing its
        // actual clipped semantics bounds with the untruncated TextLayoutResult size.
        val node=ui.onNodeWithTag(tag,useUnmergedTree=true).performScrollTo().assertIsDisplayed()
        val layouts=mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            assertTrue(get(layouts))
        }
        assertEquals(1,layouts.size)
        val layout=layouts.single()
        val lines=0 until layout.lineCount
        val ellipsis=lines.any(layout::isLineEllipsized)
        val semantics=node.fetchSemanticsNode()
        val visible=semantics.boundsInRoot
        val lineBounds=lines.joinToString(";") { line ->
            "${layout.getLineLeft(line)},${layout.getLineTop(line)},${layout.getLineRight(line)},${layout.getLineBottom(line)}:${layout.getLineEnd(line)}"
        }
        // Emit the actual dimensions before any assertions so a failure distinguishes paragraph
        // overflow, semantics reconstruction, and clipping by the list viewport.
        Log.i("RikkaFit","candidate-layout role=$role width_px=${layout.size.width} height_px=${layout.size.height} " +
            "lines=${layout.lineCount} overflow=${layout.hasVisualOverflow} ellipsis=$ellipsis " +
            "visible_width_px=${visible.width.roundToInt()} visible_height_px=${visible.height.roundToInt()} " +
            "node_width_px=${semantics.size.width} node_height_px=${semantics.size.height} " +
            "paragraph_width_px=${layout.multiParagraph.width} paragraph_height_px=${layout.multiParagraph.height} " +
            "constraints=${layout.layoutInput.constraints} overflow_width=${layout.didOverflowWidth} overflow_height=${layout.didOverflowHeight} " +
            "line_bounds_and_end=$lineBounds")
        assertFalse("Candidate content clipped: $role",layout.hasVisualOverflow)
        assertFalse("Candidate content ellipsized: $role",ellipsis)
        assertTrue("Candidate width clipped by parent: $role",visible.width+2f>=layout.size.width)
        assertTrue("Candidate height clipped by parent: $role",visible.height+2f>=layout.size.height)
        assertTrue("Candidate must have a text line: $role",layout.lineCount>0)
        assertEquals("Candidate text not fully laid out: $role",layout.layoutInput.text.length,layout.getLineEnd(layout.lineCount-1))
        for (line in lines) {
            assertTrue("Candidate line $line exceeds its width: $role",
                layout.getLineLeft(line)>=-2f && layout.getLineRight(line)<=layout.size.width+2f)
            assertTrue("Candidate line $line exceeds its height: $role",
                layout.getLineTop(line)>=-2f && layout.getLineBottom(line)<=layout.size.height+2f)
        }
    }

    private fun visibleAction(tag:String):String {
        val node=ui.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        val visible=node.boundsInRoot
        assertTrue("Action width clipped: $tag",visible.width+2f>=node.size.width)
        assertTrue("Action height clipped: $tag",visible.height+2f>=node.size.height)
        return "width_px=${node.size.width} height_px=${node.size.height} " +
            "visible_width_px=${visible.width.roundToInt()} visible_height_px=${visible.height.roundToInt()}"
    }


    @Test fun narrowLargeFontCandidatesRemainDistinctAndSelectable() {
        val longName="summarize-a-very-long-skill-name-with-a-common-prefix"
        val pluginName="Same long plugin display name shared by two installed plugins"
        val a=Mention("plugin","fixture.source.alpha",pluginName)
        val b=Mention("plugin","fixture.source.beta",pluginName)
        val c=Mention("skill","compat:compat.codex.p${"a".repeat(48)}:skill-$longName", "$longName · codex/tool-alpha")
        val d=Mention("skill","compat:compat.claude.p${"b".repeat(48)}:skill-$longName", "$longName · claude/tool-beta")
        var selected by mutableStateOf<String?>(null)
        var dark by mutableStateOf(false)
        ui.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,1.8f)) {
                MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
                    Box(Modifier.size(width=260.dp,height=220.dp).background(MaterialTheme.colorScheme.surface).testTag("candidate-viewport")) {
                        LazyColumn(Modifier.fillMaxSize().testTag("candidate-list")) {
                            items(listOf(a,b,c,d),key={it.key}) { ref ->
                                MentionCandidateRow(ref) {selected=ref.key}
                            }
                        }
                    }
                }
            }
        }
        fun select(ref:Mention,title:String,detail:String) {
            val tag="mention-choice:${ref.key}"
            ui.onNodeWithTag("candidate-list").performScrollToNode(hasTestTag(tag))
            ui.onNodeWithTag("mention-title:${ref.key}",useUnmergedTree=true).assert(hasText(title))
            ui.onNodeWithTag("mention-detail:${ref.key}",useUnmergedTree=true).assert(hasText(detail))
            assertWrapped("mention-title:${ref.key}","title")
            assertWrapped("mention-detail:${ref.key}","detail")
            ui.onNodeWithTag(tag).performClick()
            ui.runOnIdle {assertEquals(ref.key,selected)}
        }
        select(a,pluginName,a.id);select(b,pluginName,b.id)
        select(c,longName,"codex/tool-alpha");select(d,longName,"claude/tool-beta")
        val light=ui.onNodeWithTag("candidate-viewport").captureToImage().toPixelMap()
        ui.runOnIdle {dark=true}
        select(c,longName,"codex/tool-alpha")
        val night=ui.onNodeWithTag("candidate-viewport").captureToImage().toPixelMap()
        assertTrue(light.width>0 && light.height>0 && night.width==light.width && night.height==light.height)
        val lightLuminance=light[0,0].luminance();val darkLuminance=night[0,0].luminance()
        assertTrue(lightLuminance>darkLuminance)
        Log.i("RikkaFit","candidate-viewport width_px=${light.width} height_px=${light.height} font_scale=1.8 " +
            "light_luminance=$lightLuminance dark_luminance=$darkLuminance distinct_selection=true")
    }

    @Test fun shortInstallSheetAllowsAllChoicesWithLargeFont() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        var selected by mutableStateOf("")
        ui.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                MaterialTheme(colorScheme=darkColorScheme()) {
                    Box(Modifier.size(width=320.dp,height=160.dp)) {
                        PluginInstallChoices({selected="market"},{selected="zip"},{selected="github"})
                    }
                }
            }
        }
        ui.onNodeWithTag("plugin-install-choices").assert(hasScrollAction())
        for ((tag,label,action) in listOf(
            Triple("market-open",R.string.market_title,"market"),
            Triple("plugin-install-local",R.string.mod_zip,"zip"),
            Triple("plugin-install-github",R.string.mod_github,"github"))) {
            val measure=visibleAction(tag)
            ui.onNodeWithTag(tag).assert(hasText(app.getString(label))).performClick()
            ui.runOnIdle {assertEquals(action,selected)}
            Log.i("RikkaFit","install-sheet-action action=$action font_scale=2.0 viewport_dp=320x160 $measure reachable=true callback=true")
        }
    }

    @Test fun shortEmptyPluginPanelKeepsManagementReachable() {
        var managed by mutableStateOf(false)
        ui.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                MaterialTheme {
                    Box(Modifier.size(width=320.dp,height=154.dp)) {
                        PluginEmptyPanel("No plugins installed in this workspace", "Manage installed plugins") {managed=true}
                    }
                }
            }
        }
        ui.onNodeWithTag("plugin-empty-panel").assert(hasScrollAction())
        val measure=visibleAction("plugin-empty-manage")
        ui.onNodeWithTag("plugin-empty-manage").performClick()
        val image=ui.onNodeWithTag("plugin-empty-panel").captureToImage()
        assertTrue(image.width>0 && image.height>0)
        ui.runOnIdle {assertTrue(managed)}
        Log.i("RikkaFit","empty-panel-manage font_scale=2.0 viewport_dp=320x154 viewport_width_px=${image.width} " +
            "viewport_height_px=${image.height} $measure reachable=true callback=true")
    }
}
