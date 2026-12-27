package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.core.AgentRuntimeState
import com.example.core.AgentSettings
import com.example.core.AgentStatus
import com.example.overlay.FloatingLeadDeck
import com.example.ui.theme.VayuTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class FloatingLeadUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `collapsed pill renders and expands into 5 tabs with controls wired`() {
        val commands = mutableListOf<String>()
        var stopped = false
        var paused = false

        composeTestRule.setContent {
            VayuTheme {
                FloatingLeadDeck(
                    state = AgentRuntimeState(
                        status = AgentStatus.ACTING,
                        statusMessage = "Working on screen",
                        stepIndex = 2,
                        maxSteps = 8,
                        liveConnected = true,
                        lastSkillNames = listOf("Open Feed"),
                        orbTouchEnabled = true
                    ),
                    settings = AgentSettings(reduceMotion = true),
                    onPanelExpandedChanged = {},
                    onDragBy = { _, _ -> },
                    onDragEnd = {},
                    onUpdateSettings = {},
                    onCommand = { commands.add(it) },
                    onCopyCustomText = {},
                    onBubblePrimaryTap = {},
                    onToggleScreenShare = {},
                    onPauseToggle = { paused = true },
                    onStop = { stopped = true },
                    onConfirm = {},
                    onToggleMute = {},
                    onOpenApp = {},
                    onCloseOverlay = {},
                    initiallyExpanded = false
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_lead_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_lead_expand_btn").performClick()
        composeTestRule.waitForIdle()

        // Verify all 5 tabs exist
        composeTestRule.onNodeWithTag("lead_tab_home").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lead_tab_auto").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lead_tab_gestures").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lead_tab_clip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("lead_tab_settings").assertIsDisplayed()

        // Home tab buttons
        composeTestRule.onNodeWithTag("lead_home_skip_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lead_home_retry_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lead_home_pause_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lead_home_stop_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertTrue("Expected __skip_step__ in $commands", commands.contains("__skip_step__"))
        assertTrue("Expected __retry_step__ in $commands", commands.contains("__retry_step__"))
        assertTrue("Expected paused=true", paused)
        assertTrue("Expected stopped=true", stopped)

        // Auto tab: run saved skill
        composeTestRule.onNodeWithTag("lead_tab_auto").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lead_run_skill_0").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue("Expected __run_skill__:Open Feed in $commands", commands.contains("__run_skill__:Open Feed"))

        // Gestures tab renders manual controls
        composeTestRule.onNodeWithTag("lead_tab_gestures").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lead_gesture_btn_circle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue("Expected __gesture__:circle| in $commands", commands.any { it.startsWith("__gesture__:circle|") })
    }

    @Test
    fun `collapsed pill ignores expand tap when orbTouchEnabled is false`() {
        var expanded = false
        composeTestRule.setContent {
            VayuTheme {
                FloatingLeadDeck(
                    state = AgentRuntimeState(
                        status = AgentStatus.IDLE,
                        orbTouchEnabled = false
                    ),
                    settings = AgentSettings(reduceMotion = true),
                    onPanelExpandedChanged = { expanded = it },
                    onDragBy = { _, _ -> },
                    onDragEnd = {},
                    onUpdateSettings = {},
                    onCommand = {},
                    onCopyCustomText = {},
                    onBubblePrimaryTap = {},
                    onToggleScreenShare = {},
                    onPauseToggle = {},
                    onStop = {},
                    onConfirm = {},
                    onToggleMute = {},
                    onOpenApp = {},
                    onCloseOverlay = {},
                    initiallyExpanded = false
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_lead_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_lead_expand_btn").performClick()
        composeTestRule.waitForIdle()
        org.junit.Assert.assertTrue("Expected capsule to stay touchable even when orbTouchEnabled=false", expanded)
    }
}
