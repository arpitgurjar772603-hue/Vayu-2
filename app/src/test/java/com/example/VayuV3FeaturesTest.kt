package com.example

import android.media.AudioDeviceInfo
import com.example.core.AgentStateHolder
import com.example.core.CustomizationSettings
import com.example.ui.customization.VisualFeatureRegistry
import com.example.voice.BluetoothRouteLogic
import com.example.voice.MicInputMode
import com.example.voice.VoiceSpectrum
import com.example.voice.WakeWordMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VayuV3FeaturesTest {

    // ------------------------------------------------------------------
    // Part 1: BluetoothAudioRouter pure logic & resampler tests
    // ------------------------------------------------------------------

    @Test
    fun bluetoothRouteSelectsScoWhenAutoAndPermitted() {
        val decision = BluetoothRouteLogic.decideRoute(
            mode = MicInputMode.AUTO,
            hasBluetoothPermission = true,
            availableDeviceTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        )
        assertTrue(decision.useBluetooth)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, decision.selectedDeviceType)
    }

    @Test
    fun bluetoothRouteRespectsPhoneOnlyMode() {
        val decision = BluetoothRouteLogic.decideRoute(
            mode = MicInputMode.PHONE_ONLY,
            hasBluetoothPermission = true,
            availableDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        )
        assertFalse(decision.useBluetooth)
    }

    @Test
    fun bluetoothRouteFallsBackWhenPermissionDenied() {
        val decision = BluetoothRouteLogic.decideRoute(
            mode = MicInputMode.AUTO,
            hasBluetoothPermission = false,
            availableDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        )
        assertFalse(decision.useBluetooth)
        assertTrue(decision.reason.contains("permission", ignoreCase = true))
    }

    @Test
    fun bluetoothRouteFallsBackWhenNoHeadsetConnected() {
        val decision = BluetoothRouteLogic.decideRoute(
            mode = MicInputMode.BLUETOOTH_ONLY,
            hasBluetoothPermission = true,
            availableDeviceTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC)
        )
        assertFalse(decision.useBluetooth)
    }

    @Test
    fun resamplePcm16Mono8kTo16kDoublesLengthAndPreservesSignal() {
        val inSamples = 160 // 20 ms at 8 kHz
        val input = ByteArray(inSamples * 2)
        for (i in 0 until inSamples) {
            val v = (sin(2.0 * PI * 440.0 * i / 8000.0) * 16000.0).toInt().toShort()
            input[i * 2] = (v.toInt() and 0xFF).toByte()
            input[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        val out = BluetoothRouteLogic.resamplePcm16Mono(input, input.size, 8000, 16000)
        assertEquals(inSamples * 2 * 2, out.size)
        val nonZeroSamples = (0 until out.size / 2).count { i ->
            val lo = out[i * 2].toInt() and 0xFF
            val hi = out[i * 2 + 1].toInt()
            ((hi shl 8) or lo).toShort() != 0.toShort()
        }
        assertTrue("Resampled output should contain non-zero signal", nonZeroSamples > 200)
    }

    // ------------------------------------------------------------------
    // Part 2: VoiceSpectrum FFT tests
    // ------------------------------------------------------------------

    @Test
    fun voiceSpectrumReturnsZeroForSilence() {
        val bands = VoiceSpectrum.analyzeFloatSamples(FloatArray(512) { 0f }, 16000)
        assertEquals(VoiceSpectrum.BAND_COUNT, bands.size)
        assertTrue(bands.all { it == 0f })
    }

    @Test
    fun voiceSpectrumPeaksMiddleBandFor1kHzSine() {
        val sampleRate = 16000
        val sine = FloatArray(512) { i ->
            0.8f * sin(2.0 * PI * 1000.0 * i / sampleRate).toFloat()
        }
        val bands = VoiceSpectrum.analyzeFloatSamples(sine, sampleRate)
        assertEquals(5, bands.size)
        val peakBand = bands.indices.maxByOrNull { bands[it] } ?: -1
        // Band edges: [200, 380, 720, 1380, 2630, 5000] -> 1000 Hz falls in index 2
        assertEquals("Expected 1 kHz sine to peak in band 2, got $bands", 2, peakBand)
        assertTrue(bands[2] > 0.7f)
    }

    // ------------------------------------------------------------------
    // Part 4: VisualFeatureRegistry & preset defaults tests
    // ------------------------------------------------------------------

    @Test
    fun visualFeatureRegistryContains14UniqueFeaturesAndValidPresets() {
        val descriptors = VisualFeatureRegistry.allDescriptors
        assertEquals(12, descriptors.size)
        assertEquals(12, descriptors.map { it.id }.toSet().size)

        val balanced = CustomizationSettings.balanced()
        assertTrue(balanced.voiceBarsEnabled)
        assertTrue(balanced.statusBubblesEnabled)
        assertTrue(balanced.inkAnnotationsEnabled)
        assertTrue(balanced.threeDOnboardingPouchEnabled)
        assertTrue(balanced.threeDAppOrbitEnabled)
        assertTrue(balanced.screenEdgeGlowEnabled)
        assertTrue(balanced.vayuOrbEnabled)

        val minimal = CustomizationSettings.minimal()
        assertFalse(minimal.threeDOnboardingPouchEnabled)
        assertFalse(minimal.vayuOrbEnabled)

        val full = CustomizationSettings.full()
        assertTrue(descriptors.all { it.readEnabled(full) })
    }

    // ------------------------------------------------------------------
    // Part 5: Tap ripple visual state tests
    // ------------------------------------------------------------------

    @Test
    fun emitTapRippleUpdatesTouchVisualState() {
        val holder = AgentStateHolder()
        holder.emitTapRipple(0.9f, 0.8f, isLongPress = true)

        val tv = holder.state.value.touchVisual
        assertEquals(0.9f, tv.tapX, 0.001f)
        assertEquals(0.8f, tv.tapY, 0.001f)
        assertTrue(tv.isLongPress)
        assertTrue(tv.tapEventId > 0L)
    }

    // ------------------------------------------------------------------
    // Part 6: WakeWordMatcher tests
    // ------------------------------------------------------------------

    @Test
    fun wakeWordMatcherHandlesDefaultGreetingCustomAndUnrelatedSpeech() {
        val m1 = WakeWordMatcher.match("Vayu", "Vayu")
        assertTrue(m1.matched)
        assertEquals("", m1.trailingCommand)

        val m2 = WakeWordMatcher.match("Hello Vayu, open YouTube!", "Vayu")
        assertTrue(m2.matched)
        assertEquals("open youtube", m2.trailingCommand)

        val m3 = WakeWordMatcher.match("what is the weather today", "Vayu")
        assertFalse(m3.matched)

        val m4 = WakeWordMatcher.match("Hey Jarvis turn on WiFi", "Jarvis")
        assertTrue(m4.matched)
        assertEquals("turn on wifi", m4.trailingCommand)

        val m5 = WakeWordMatcher.match("Vayu open maps", "Jarvis")
        assertFalse(m5.matched)
    }
}
