package dev.decibelle.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.OutputRouteType
import dev.decibelle.core.dsp.safety.OutputDeviceMatcher
import java.security.MessageDigest
import java.util.Locale

/**
 * Watches media output devices (`GET_DEVICES_OUTPUTS`) and reports the most likely active media
 * route plus every connected output as stable [OutputDeviceKey] fingerprints.
 *
 * Raw MAC addresses never leave this class; they are hashed (SHA-256, truncated) first.
 * Callbacks are delivered on the main thread.
 */
@MainThread
class OutputRouteMonitor(
    context: Context,
    private val onRouteChanged: (activeDevice: OutputDeviceKey, allOutputDevices: List<OutputDeviceKey>) -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var registered = false
    private var lastSignature: String? = null

    private val refreshRunnable = Runnable { refresh(force = false) }

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            // Ear-safety: bypass debounce immediately when headphones/earbuds/USB-DAC connect.
            val urgent = addedDevices?.any { d ->
                d.isSink && mapRouteType(d.type)?.let(OutputDeviceMatcher::isHighSensitivityRoute) == true
            } == true
            if (urgent) {
                mainHandler.removeCallbacks(refreshRunnable)
                refresh(force = false)
            } else {
                scheduleRefresh()
            }
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = scheduleRefresh()
    }

    /** Last reported active device, if any. */
    var activeDevice: OutputDeviceKey? = null
        private set

    fun start() {
        if (registered) return
        val am = audioManager ?: return
        try {
            // Registration immediately reports currently connected devices via onAudioDevicesAdded.
            am.registerAudioDeviceCallback(callback, mainHandler)
            registered = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "AudioDeviceCallback registration failed", e)
        }
        refresh(force = true)
    }

    fun stop() {
        mainHandler.removeCallbacks(refreshRunnable)
        if (!registered) return
        try {
            audioManager?.unregisterAudioDeviceCallback(callback)
        } catch (e: RuntimeException) {
            // Ignore.
        }
        registered = false
    }

    /** Re-reads the device list and emits if it differs from the last emission (or [force]). */
    fun refresh(force: Boolean = false) {
        val am = audioManager ?: return
        val devices: Array<AudioDeviceInfo> = try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "getDevices failed", e)
            return
        }

        val canReadBluetooth = hasBluetoothConnectPermission()
        val mapped = ArrayList<Pair<Int, OutputDeviceKey>>(devices.size)
        for (device in devices) {
            val key: OutputDeviceKey? = try {
                toDeviceKey(device, canReadBluetooth)
            } catch (e: SecurityException) {
                // Bluetooth details revoked mid-call: fall back to an anonymous fingerprint.
                try {
                    toDeviceKey(device, canReadBluetooth = false)
                } catch (inner: RuntimeException) {
                    null
                }
            } catch (e: RuntimeException) {
                null
            }
            if (key == null) continue
            mapped += routePriority(key.routeType) to key
        }

        val all = mapped.map { it.second }.distinctBy { it.id }
            .ifEmpty { listOf(SPEAKER_KEY) }
        val active = mapped.maxByOrNull { it.first }?.second ?: SPEAKER_KEY

        val signature = buildString {
            append(active.id).append('|').append(active.displayName)
            for (k in all) append(';').append(k.id)
        }
        if (!force && signature == lastSignature) return
        lastSignature = signature
        activeDevice = active
        onRouteChanged(active, all)
    }

    private fun scheduleRefresh() {
        // Debounce bursts (BT profiles connect in quick succession).
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, DEBOUNCE_MS)
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } catch (e: RuntimeException) {
            false
        }
    }

    private fun toDeviceKey(device: AudioDeviceInfo, canReadBluetooth: Boolean): OutputDeviceKey? {
        if (!device.isSink) return null
        val routeType = mapRouteType(device.type) ?: return null
        if (routeType == OutputRouteType.SPEAKER) return SPEAKER_KEY

        val isBluetooth = routeType == OutputRouteType.BLUETOOTH_A2DP || routeType == OutputRouteType.BLUETOOTH_LE
        val productName = if (isBluetooth && !canReadBluetooth) {
            null
        } else {
            safeProductName(device)
        }
        val address = if (isBluetooth && !canReadBluetooth) null else safeAddress(device)

        val typeToken = routeType.name.lowercase(Locale.US)
        val addressHash = address?.let { hash("${device.type}|${it.uppercase(Locale.US)}") }
        val identity = when {
            addressHash != null -> addressHash
            !productName.isNullOrBlank() && routeType != OutputRouteType.WIRED_HEADPHONES ->
                hash("${device.type}|name|${productName.lowercase(Locale.US)}")
            else -> null
        }
        val id = if (identity != null) "$typeToken:$identity" else typeToken
        // Wired jacks report codec/driver names ("h2w", the phone model, ...): use a friendly label.
        val displayName = productName
            ?.takeIf { routeType != OutputRouteType.WIRED_HEADPHONES && it.isNotBlank() && !isGenericName(it) }
            ?: defaultName(routeType, device.type)
        return OutputDeviceKey(id = id, displayName = displayName, routeType = routeType, addressHash = addressHash)
    }

    private fun safeProductName(device: AudioDeviceInfo): String? = try {
        device.productName?.toString()?.trim()?.replace(WHITESPACE, " ")?.takeIf { it.isNotEmpty() }
    } catch (e: SecurityException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun safeAddress(device: AudioDeviceInfo): String? = try {
        device.address?.trim()?.takeIf { it.isNotEmpty() && it != "00:00:00:00:00:00" && it != "0" }
    } catch (e: SecurityException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    /** The speaker reports the phone model as product name; that is not a useful label. */
    private fun isGenericName(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n == Build.MODEL.lowercase(Locale.US) || n == "bluetooth" || n == "usb"
    }

    private fun defaultName(routeType: OutputRouteType, androidType: Int): String = when (routeType) {
        OutputRouteType.SPEAKER -> "Phone speaker"
        OutputRouteType.WIRED_HEADPHONES -> if (androidType == AudioDeviceInfo.TYPE_WIRED_HEADSET) "Wired headset" else "Wired headphones"
        OutputRouteType.USB_DAC -> "USB DAC"
        OutputRouteType.BLUETOOTH_A2DP -> "Bluetooth audio"
        OutputRouteType.BLUETOOTH_LE -> "Bluetooth LE audio"
        OutputRouteType.OTHER -> when (androidType) {
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI"
            AudioDeviceInfo.TYPE_DOCK -> "Dock"
            else -> "External output"
        }
    }

    /** Higher wins when guessing which connected output currently carries media. */
    private fun routePriority(routeType: OutputRouteType): Int = when (routeType) {
        OutputRouteType.USB_DAC -> 60
        OutputRouteType.WIRED_HEADPHONES -> 50
        OutputRouteType.BLUETOOTH_LE -> 45
        OutputRouteType.BLUETOOTH_A2DP -> 40
        OutputRouteType.OTHER -> 20
        OutputRouteType.SPEAKER -> 0
    }

    companion object {
        private const val TAG = "OutputRouteMonitor"
        private const val DEBOUNCE_MS = 250L
        private val WHITESPACE = Regex("\\s+")

        val SPEAKER_KEY = OutputDeviceKey(id = "speaker", displayName = "Phone speaker", routeType = OutputRouteType.SPEAKER)

        /**
         * Maps an [AudioDeviceInfo] type to a media [OutputRouteType], or `null` for outputs that
         * never carry media playback (earpiece, telephony, SCO, submix, bus, ...).
         */
        fun mapRouteType(type: Int): OutputRouteType? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                    return OutputRouteType.BLUETOOTH_LE
                }
                if (type == AudioDeviceInfo.TYPE_HDMI_EARC) return OutputRouteType.OTHER
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (type == AudioDeviceInfo.TYPE_BLE_BROADCAST) return OutputRouteType.BLUETOOTH_LE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE) return OutputRouteType.SPEAKER
            }
            return when (type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> OutputRouteType.SPEAKER
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_AUX_LINE,
                -> OutputRouteType.WIRED_HEADPHONES
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                -> OutputRouteType.USB_DAC
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> OutputRouteType.BLUETOOTH_A2DP
                // ASHA hearing aids sit in the ear canal: treat as a high-sensitivity BLE route.
                AudioDeviceInfo.TYPE_HEARING_AID -> OutputRouteType.BLUETOOTH_LE
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_LINE_DIGITAL,
                AudioDeviceInfo.TYPE_DOCK,
                AudioDeviceInfo.TYPE_IP,
                -> OutputRouteType.OTHER
                else -> null
            }
        }

        /** SHA-256 → first 12 hex chars; stable across app restarts, irreversible. */
        fun hash(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(12)
            for (i in 0 until 6) {
                val b = digest[i].toInt() and 0xFF
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
