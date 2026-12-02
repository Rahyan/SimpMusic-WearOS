package com.maxrave.simpmusic.wear

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.maxrave.common.*
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import kotlin.math.*

/** App-only attenuation fills the gaps between Android's native music-volume steps. */
class WatchVolume(context: Context) {
    data class Snapshot(val percent: Int, val step: Int, val nativeIndex: Int, val nativeMaximum: Int, val gain: Float)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val preferences = context.getSharedPreferences("watch_volume", Context.MODE_PRIVATE)
    private var player: MediaPlayerInterface? = null
    private var lastIndex = -1
    private var lastMaximum = -1
    private var percent = 0
    private var gain = 1f
    private var step = preferences.getInt("step", 5).takeIf { it in listOf(0, 1, 2, 5) } ?: 5
    private var routes = routeKey()
    private var attached = false

    private fun routeKey() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { "${it.type}:${it.id}" }.sorted().joinToString(",")
    fun attach(target: MediaPlayerInterface) {
        player = target
        if (attached) { applyGain(); return }
        attached = true
        lastIndex = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        lastMaximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        percent = (lastIndex * 100f / lastMaximum).roundToInt()
        if (step != 0 && preferences.getInt("index", -1) == lastIndex && preferences.getString("route", "") == routes) {
            percent = preferences.getInt("percent", percent).coerceIn(0, 100)
            gain = preferences.getFloat("gain", 1f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        }
        applyGain()
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            private fun changed() { val next = routeKey(); if (next != routes) { routes = next; resetToSystem() } }
            override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) = changed()
            override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) = changed()
        }, Handler(Looper.getMainLooper()))
    }
    private fun applyGain() { WatchPlaybackGain.value = gain; player?.volume = gain }
    private fun persist() { preferences.edit().putInt("step", step).putInt("index", lastIndex).putInt("percent", percent)
        .putFloat("gain", gain).putString("route", routes).apply() }
    private fun resetToSystem() {
        lastIndex = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        lastMaximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        percent = (lastIndex * 100f / lastMaximum).roundToInt().coerceIn(0, 100)
        gain = 1f; applyGain(); persist()
    }
    fun snapshot(): Snapshot {
        val index = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (index != lastIndex || maximum != lastMaximum) resetToSystem()
        return Snapshot(percent, step, lastIndex, lastMaximum, gain)
    }
    fun setStep(value: Int): Snapshot { require(value in listOf(0, 1, 2, 5)); step = value; if (value == 0) resetToSystem() else persist(); return snapshot() }
    fun adjust(detents: Int): Snapshot {
        val current = snapshot()
        if (step == 0) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (current.nativeIndex.toLong() + detents).coerceIn(0, current.nativeMaximum.toLong()).toInt(), 0)
            resetToSystem(); return snapshot()
        }
        return setPercent(nextVolumePercent(current.percent, detents, step))
    }
    @Suppress("DEPRECATION")
    fun setPercent(value: Int): Snapshot {
        val current = snapshot(); val requested = value.coerceIn(0, 100)
        val exact = requested * current.nativeMaximum / 100.0
        val low = floor(exact).toInt(); val high = ceil(exact).toInt()
        val device = when { audio.isBluetoothA2dpOn -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            audio.isWiredHeadsetOn -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES; else -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        fun db(index: Int): Float? = if (Build.VERSION.SDK_INT >= 28) runCatching {
            audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, device) }.getOrNull() else null
        val target = fineVolumeTarget(requested, current.nativeMaximum, db(low), db(high))
        // Attenuate before increasing the coarse index, so there is no brief louder intermediate step.
        gain = min(gain, target.gain); applyGain()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target.systemIndex, 0)
        lastIndex = audio.getStreamVolume(AudioManager.STREAM_MUSIC); lastMaximum = current.nativeMaximum
        if (lastIndex != target.systemIndex) { resetToSystem(); return snapshot() }
        percent = requested; gain = target.gain; applyGain(); persist()
        return snapshot()
    }
}
