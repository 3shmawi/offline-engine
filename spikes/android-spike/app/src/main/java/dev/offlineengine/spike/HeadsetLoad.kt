package dev.offlineengine.spike

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Simulates the radio and CPU load of a voice call: call-mode audio session, microphone
 * capture (discarded) and silent playback, routed to a Bluetooth headset over HFP/SCO when
 * one is connected. Used to test BLE throughput while the headset shares the radio.
 */
@SuppressLint("MissingPermission")
class HeadsetLoad(context: Context, private val events: (String, String) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    @Volatile private var running = false
    private val listenerExecutor = Executors.newSingleThreadExecutor()
    private var deviceListener: Any? = null

    fun start() {
        running = true
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        routeToHeadset()
        val rate = 16_000
        val minIn = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minIn * 2,
        )
        val minOut = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val trk = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            )
            .setBufferSizeInBytes(minOut * 2)
            .build()
        record = rec
        track = trk
        rec.startRecording()
        trk.play()
        thread(name = "headset-load", isDaemon = true) {
            val buf = ShortArray(320) // 20 ms
            val silence = ShortArray(320)
            while (running) {
                rec.read(buf, 0, buf.size)
                trk.write(silence, 0, silence.size)
            }
        }
        events("headset_load", "started route=${currentRoute()}")
    }

    private fun routeToHeadset() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val sco = am.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            if (sco != null) am.setCommunicationDevice(sco)
            val l = AudioManager.OnCommunicationDeviceChangedListener { d ->
                events("route_change", describe(d))
            }
            am.addOnCommunicationDeviceChangedListener(listenerExecutor, l)
            deviceListener = l
        } else {
            @Suppress("DEPRECATION")
            am.startBluetoothSco()
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn = true
        }
    }

    fun currentRoute(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) describe(am.communicationDevice) else "sco=${@Suppress("DEPRECATION") am.isBluetoothScoOn}"

    private fun describe(d: AudioDeviceInfo?): String =
        if (d == null) "none" else "type=${d.type} name=${d.productName}"

    fun stop() {
        running = false
        runCatching { record?.stop(); record?.release() }
        runCatching { track?.stop(); track?.release() }
        record = null
        track = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (deviceListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
                am.removeOnCommunicationDeviceChangedListener(it)
            }
            am.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            am.stopBluetoothSco()
        }
        am.mode = AudioManager.MODE_NORMAL
        events("headset_load", "stopped")
    }
}
