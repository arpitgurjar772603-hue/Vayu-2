package com.example.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

enum class MicInputMode(val label: String, val subtitle: String) {
    AUTO("Auto", "Bluetooth headset if connected, otherwise phone mic"),
    PHONE_ONLY("Phone mic only", "Always capture from built-in phone mic"),
    BLUETOOTH_ONLY("Bluetooth headset only", "Prefer Bluetooth headset mic when connected")
}

enum class ActiveMicRoute(val label: String) {
    PHONE("Phone mic"),
    BLUETOOTH("Bluetooth mic")
}

data class MicRouteDecision(
    val useBluetooth: Boolean,
    val reason: String,
    val selectedDeviceType: Int? = null
)

/**
 * Pure decision & resampling logic separated for clean JVM unit testing.
 */
object BluetoothRouteLogic {
    fun isBluetoothMicType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    /**
     * Picks the best Bluetooth mic type from available device types.
     * Prefers BLE headset on API 31+ or Bluetooth SCO when available.
     */
    fun pickPreferredBluetoothType(availableTypes: List<Int>): Int? {
        if (availableTypes.contains(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)) {
            return AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            availableTypes.contains(AudioDeviceInfo.TYPE_BLE_HEADSET)
        ) {
            return AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        return null
    }

    fun decideRoute(
        mode: MicInputMode,
        hasBluetoothPermission: Boolean,
        availableDeviceTypes: List<Int>
    ): MicRouteDecision {
        if (mode == MicInputMode.PHONE_ONLY) {
            return MicRouteDecision(false, "User selected Phone mic only")
        }
        val preferred = pickPreferredBluetoothType(availableDeviceTypes)
        if (!hasBluetoothPermission) {
            return MicRouteDecision(
                useBluetooth = false,
                reason = "BLUETOOTH_CONNECT permission denied; falling back to phone mic"
            )
        }
        if (preferred == null) {
            return MicRouteDecision(
                useBluetooth = false,
                reason = if (mode == MicInputMode.BLUETOOTH_ONLY) {
                    "No Bluetooth headset mic connected; falling back to phone mic"
                } else {
                    "No Bluetooth headset connected; using phone mic"
                }
            )
        }
        val label = if (preferred == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) "SCO" else "BLE Headset"
        return MicRouteDecision(
            useBluetooth = true,
            reason = "Routing to Bluetooth $label microphone",
            selectedDeviceType = preferred
        )
    }

    /**
     * Linear PCM 16-bit mono resampler (e.g., 8 kHz Bluetooth SCO -> 16 kHz Gemini Live).
     */
    fun resamplePcm16Mono(input: ByteArray, length: Int, fromRate: Int, toRate: Int): ByteArray {
        val safeLen = length - (length % 2)
        if (safeLen <= 0 || fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
            return input.copyOf(safeLen.coerceAtLeast(0))
        }
        val inSamples = safeLen / 2
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outSamples = (inSamples / ratio).toInt().coerceAtLeast(1)
        val out = ByteArray(outSamples * 2)

        for (i in 0 until outSamples) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, inSamples - 1)
            val idx1 = (idx0 + 1).coerceIn(0, inSamples - 1)
            val frac = srcPos - idx0

            val s0 = readSample(input, idx0 * 2).toDouble()
            val s1 = readSample(input, idx1 * 2).toDouble()
            val interp = (s0 + (s1 - s0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            out[i * 2] = (interp and 0xFF).toByte()
            out[i * 2 + 1] = ((interp shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun readSample(buf: ByteArray, byteOffset: Int): Short {
        val lo = buf[byteOffset].toInt() and 0xFF
        val hi = buf[byteOffset + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }
}

/**
 * Safely manages Bluetooth headset microphone routing across Android 8–16:
 * - API 31+: AudioManager.setCommunicationDevice / clearCommunicationDevice
 * - API <=30: startBluetoothSco + setBluetoothScoOn + SCO connected broadcast (3s timeout)
 * - Tracks whether Vayu itself set MODE_IN_COMMUNICATION so silence diagnostics stay accurate
 * - Listens for mid-session headset connect/disconnect via AudioDeviceCallback
 */
class BluetoothAudioRouter(
    private val context: Context?,
    private val audioManager: AudioManager?,
    private val onLog: (String) -> Unit = {},
    private val onRouteChanged: (ActiveMicRoute, String) -> Unit = { _, _ -> }
) {
    @Volatile var isBluetoothRouteActive: Boolean = false
        private set

    @Volatile var vayuSetCommunicationMode: Boolean = false
        private set

    @Volatile var activeRoute: ActiveMicRoute = ActiveMicRoute.PHONE
        private set

    private var previousAudioMode: Int? = null
    private var scoReceiver: BroadcastReceiver? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var headsetChangeListener: ((connected: Boolean) -> Unit)? = null
    private var lastKnownBtAvailable: Boolean = false

    fun hasBluetoothConnectPermission(): Boolean {
        val ctx = context ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun getAvailableBtCommDevices(): List<AudioDeviceInfo> {
        val am = audioManager ?: return emptyList()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                am.availableCommunicationDevices.filter {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    fun findBluetoothInputDevice(): AudioDeviceInfo? {
        val am = audioManager ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                } else null
        }.getOrNull()
    }

    fun findBluetoothOutputDevice(): AudioDeviceInfo? {
        val am = audioManager ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                } else null
        }.getOrNull()
    }

    fun isBluetoothMicAvailable(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getAvailableBtCommDevices().isNotEmpty() || findBluetoothInputDevice() != null
        } else {
            findBluetoothInputDevice() != null
        }
    }

    fun describeOutputRoute(): String {
        val am = audioManager ?: return "Speaker"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return "Speaker"
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        return when {
            outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) } -> "Bluetooth"
            outputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> "Wired"
            outputs.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } && am.mode == AudioManager.MODE_IN_COMMUNICATION -> "Earpiece"
            else -> "Speaker"
        }
    }

    suspend fun activateRoute(mode: MicInputMode): ActiveMicRoute {
        val am = audioManager ?: return ActiveMicRoute.PHONE
        val hasPerm = hasBluetoothConnectPermission()
        val availableTypes = if (hasPerm) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getAvailableBtCommDevices().map { it.type } +
                    listOfNotNull(findBluetoothInputDevice()?.type)).distinct()
            } else {
                listOfNotNull(findBluetoothInputDevice()?.type)
            }
        } else emptyList()

        val decision = BluetoothRouteLogic.decideRoute(mode, hasPerm, availableTypes)
        if (!decision.useBluetooth) {
            if (isBluetoothRouteActive || vayuSetCommunicationMode) {
                release()
            }
            onLog(decision.reason)
            activeRoute = ActiveMicRoute.PHONE
            onRouteChanged(ActiveMicRoute.PHONE, decision.reason)
            return ActiveMicRoute.PHONE
        }

        // Save prior mode so we restore it cleanly on release
        if (previousAudioMode == null) {
            previousAudioMode = runCatching { am.mode }.getOrNull()
        }
        val modeSet = runCatching {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            true
        }.getOrDefault(false)
        if (modeSet) {
            vayuSetCommunicationMode = true
            (context?.applicationContext as? com.example.VayuApplication)?.vayuUsingCommMode = true
        }

        val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            routeApi31(am)
        } else {
            routeLegacySco(am)
        }

        if (routed) {
            isBluetoothRouteActive = true
            activeRoute = ActiveMicRoute.BLUETOOTH
            onLog("Bluetooth mic route active")
            onRouteChanged(ActiveMicRoute.BLUETOOTH, "Bluetooth headset mic active")
            return ActiveMicRoute.BLUETOOTH
        } else {
            // Fall back safely to phone mic without keeping MODE_IN_COMMUNICATION locked
            onLog("Bluetooth route failed; falling back to phone mic")
            release()
            activeRoute = ActiveMicRoute.PHONE
            onRouteChanged(ActiveMicRoute.PHONE, "Bluetooth route failed; using phone mic")
            return ActiveMicRoute.PHONE
        }
    }

    private fun routeApi31(am: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val devs = getAvailableBtCommDevices()
        val target = devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            ?: return false
        return runCatching { am.setCommunicationDevice(target) }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private suspend fun routeLegacySco(am: AudioManager): Boolean {
        val ctx = context ?: return false
        if (am.isBluetoothScoOn) return true

        val connected = CompletableDeferred<Boolean>()
        unregisterScoReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(
                    AudioManager.EXTRA_SCO_AUDIO_STATE,
                    AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                ) ?: return
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                    if (!connected.isCompleted) connected.complete(true)
                } else if (state == AudioManager.SCO_AUDIO_STATE_ERROR) {
                    if (!connected.isCompleted) connected.complete(false)
                }
            }
        }
        scoReceiver = receiver
        val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter)
            }
            am.startBluetoothSco()
            am.isBluetoothScoOn = true
        }.onFailure {
            unregisterScoReceiver()
            return false
        }

        val ok = withTimeoutOrNull(3_000L) { connected.await() } ?: false
        if (!ok) {
            runCatching {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
            unregisterScoReceiver()
        }
        return ok
    }

    fun applyPreferredInputDevice(recorder: AudioRecord) {
        if (!isBluetoothRouteActive) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val btIn = findBluetoothInputDevice() ?: return
        runCatching {
            val ok = recorder.setPreferredDevice(btIn)
            onLog("AudioRecord preferred Bluetooth device set: $ok")
        }
    }

    fun startWatchingHeadset(onChanged: (connected: Boolean) -> Unit) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        stopWatchingHeadset()
        headsetChangeListener = onChanged
        lastKnownBtAvailable = isBluetoothMicAvailable()

        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val nowAvail = isBluetoothMicAvailable()
                if (nowAvail && !lastKnownBtAvailable) {
                    lastKnownBtAvailable = true
                    onLog("Bluetooth headset connected mid-session")
                    headsetChangeListener?.invoke(true)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val nowAvail = isBluetoothMicAvailable()
                if (!nowAvail && lastKnownBtAvailable) {
                    lastKnownBtAvailable = false
                    onLog("Bluetooth headset disconnected mid-session")
                    headsetChangeListener?.invoke(false)
                }
            }
        }
        deviceCallback = cb
        runCatching { am.registerAudioDeviceCallback(cb, null) }
    }

    fun stopWatchingHeadset() {
        val am = audioManager ?: return
        val cb = deviceCallback ?: return
        deviceCallback = null
        headsetChangeListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { am.unregisterAudioDeviceCallback(cb) }
        }
    }

    private fun unregisterScoReceiver() {
        val ctx = context ?: return
        val r = scoReceiver ?: return
        scoReceiver = null
        runCatching { ctx.unregisterReceiver(r) }
    }

    @Suppress("DEPRECATION")
    fun release() {
        val am = audioManager
        unregisterScoReceiver()
        if (am != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { am.clearCommunicationDevice() }
            } else {
                runCatching {
                    am.isBluetoothScoOn = false
                    am.stopBluetoothSco()
                }
            }
            if (vayuSetCommunicationMode) {
                val restore = previousAudioMode ?: AudioManager.MODE_NORMAL
                runCatching { am.mode = restore }
            }
        }
        previousAudioMode = null
        vayuSetCommunicationMode = false
        (context?.applicationContext as? com.example.VayuApplication)?.vayuUsingCommMode = false
        isBluetoothRouteActive = false
        if (activeRoute != ActiveMicRoute.PHONE) {
            activeRoute = ActiveMicRoute.PHONE
            onRouteChanged(ActiveMicRoute.PHONE, "Using phone mic")
        }
    }
}
