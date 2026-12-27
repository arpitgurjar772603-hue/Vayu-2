package com.example

import com.example.core.MicGuardPolicy
import com.example.core.MicGuardState
import com.example.core.MicPauseReason
import com.example.core.PauseForMediaMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicGuardTest {

    @Test
    fun defaultStateKeepsCapsuleTouchableAndNotPaused() {
        val state = MicGuardState()
        assertTrue(state.orbTouchEnabled)
        assertFalse(state.paused)
        assertNull(state.notificationPauseText)
    }

    @Test
    fun callAlwaysWinsOverMediaAndManualOverrideWhileCapsuleRemainsTouchable() {
        val st = MicGuardPolicy.evaluate(
            inCall = true,
            mediaPlaying = true,
            pauseForMediaMode = PauseForMediaMode.NEVER,
            screenInteractive = false,
            manualSessionOverride = true
        )
        assertTrue(st.paused)
        assertEquals(MicPauseReason.CALL, st.reason)
        assertTrue(st.orbTouchEnabled)
        assertEquals("Paused: call in progress", st.notificationPauseText)
        assertEquals("Paused for call", st.homeStatusLabel)
    }

    @Test
    fun mediaPlayingPausesAndAutoResumesWhenStopped() {
        val mediaAlways = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = true,
            pauseForMediaMode = PauseForMediaMode.ALWAYS,
            screenInteractive = false,
            manualSessionOverride = false
        )
        assertTrue(mediaAlways.paused)
        assertEquals(MicPauseReason.MEDIA, mediaAlways.reason)
        assertTrue(mediaAlways.orbTouchEnabled)
        assertEquals("Paused: media playing", mediaAlways.notificationPauseText)
        assertEquals("Paused for media", mediaAlways.homeStatusLabel)

        val afterMediaStopped = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = false,
            pauseForMediaMode = PauseForMediaMode.ALWAYS,
            screenInteractive = true,
            manualSessionOverride = false
        )
        assertFalse(afterMediaStopped.paused)
        assertEquals(MicPauseReason.NONE, afterMediaStopped.reason)
        assertTrue(afterMediaStopped.orbTouchEnabled)

        val manualDuringMedia = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = true,
            pauseForMediaMode = PauseForMediaMode.ALWAYS,
            screenInteractive = true,
            manualSessionOverride = true
        )
        assertFalse(manualDuringMedia.paused)
        assertEquals(MicPauseReason.NONE, manualDuringMedia.reason)
        assertTrue(manualDuringMedia.orbTouchEnabled)
    }

    @Test
    fun pauseModesRespectScreenStateAndNever() {
        val screenOff = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = true,
            pauseForMediaMode = PauseForMediaMode.SCREEN_ON_ONLY,
            screenInteractive = false,
            manualSessionOverride = false
        )
        assertFalse(screenOff.paused)
        assertTrue(screenOff.orbTouchEnabled)

        val neverMode = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = true,
            pauseForMediaMode = PauseForMediaMode.NEVER,
            screenInteractive = true,
            manualSessionOverride = false
        )
        assertFalse(neverMode.paused)
        assertTrue(neverMode.orbTouchEnabled)

        val idle = MicGuardPolicy.evaluate(
            inCall = false,
            mediaPlaying = false,
            pauseForMediaMode = PauseForMediaMode.ALWAYS,
            screenInteractive = true,
            manualSessionOverride = false
        )
        assertFalse(idle.paused)
        assertTrue(idle.orbTouchEnabled)
    }
}
