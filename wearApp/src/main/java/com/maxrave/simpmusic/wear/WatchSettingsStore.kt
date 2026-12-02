package com.maxrave.simpmusic.wear

import android.content.Context
import com.maxrave.common.*
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.koin.core.context.GlobalContext

/** Pick up an already-synced Data Item too, including after installing the watch app later. */
internal suspend fun refreshPhonePalette(context: Context, data: DataStoreManager) {
    val palette = kotlinx.coroutines.withTimeoutOrNull(3_000) { kotlinx.coroutines.suspendCancellableCoroutine<PhonePalette?> { continuation ->
        com.google.android.gms.wearable.Wearable.getDataClient(context)
            .getDataItems(android.net.Uri.parse("wear://*${PhonePalette.PATH}"), com.google.android.gms.wearable.DataClient.FILTER_LITERAL)
            .addOnSuccessListener { buffer ->
                val value = try {
                    buffer.asSequence().mapNotNull { item -> runCatching {
                        val raw = com.google.android.gms.wearable.DataMapItem.fromDataItem(item).dataMap.getString("palette").orEmpty()
                        require(raw.length <= 256)
                        PhonePalette.fromJson(JSONObject(raw))
                    }.getOrNull() }.firstOrNull()
                } finally { buffer.release() }
                if (continuation.isActive) continuation.resumeWith(Result.success(value))
            }.addOnFailureListener { if (continuation.isActive) continuation.resumeWith(Result.success(null)) }
    } }
    if (palette != null) data.putString(PhonePalette.KEY, palette.toJson().toString())
}

/** Same storage as the native watch settings. A response contains confirmed values only. */
internal class WatchSettingsStore(context: Context) {
    private val app = context.applicationContext as WearSimpMusicApplication
    private val data: DataStoreManager get() = GlobalContext.get().get()
    private fun updates() = AppUpdateStore(app, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), ReleaseApp.WATCH)
    suspend fun read(setting: WatchSetting): String = when (setting) {
        WatchSetting.VOLUME -> withContext(Dispatchers.Main.immediate) { app.watchVolume.snapshot().step.toString() }
        WatchSetting.NORMALIZE -> data.normalizeVolume.first()
        WatchSetting.SILENCE -> data.skipSilent.first()
        WatchSetting.ENDLESS -> data.endlessQueue.first()
        WatchSetting.RESTORE -> data.saveStateOfPlayback.first()
        WatchSetting.RECENT -> data.saveRecentSongAndQueue.first()
        WatchSetting.EXPLICIT -> data.explicitContentEnabled.first()
        WatchSetting.WATCH_TIME -> data.sendBackToGoogle.first()
        WatchSetting.SPONSOR -> data.sponsorBlockEnabled.first()
        WatchSetting.PROXY -> data.streamProxyFallback.first()
        WatchSetting.UPDATES -> if (updates().automaticEnabled()) "TRUE" else "FALSE"
        else -> data.getString(setting.key).first()?.takeIf { value -> setting.choices.any { it.value == value } } ?: setting.default
    }
    suspend fun write(setting: WatchSetting, value: String) {
        setting.validate(value)
        val enabled = value == "TRUE"
        when (setting) {
            WatchSetting.VOLUME -> withContext(Dispatchers.Main.immediate) { app.watchVolume.setStep(value.toInt()); Unit }
            WatchSetting.NORMALIZE -> data.setNormalizeVolume(enabled)
            WatchSetting.SILENCE -> data.setSkipSilent(enabled)
            WatchSetting.ENDLESS -> data.setEndlessQueue(enabled)
            WatchSetting.RESTORE -> data.setSaveStateOfPlayback(enabled)
            WatchSetting.RECENT -> data.setSaveRecentSongAndQueue(enabled)
            WatchSetting.EXPLICIT -> data.setExplicitContentEnabled(enabled)
            WatchSetting.WATCH_TIME -> data.setSendBackToGoogle(enabled)
            WatchSetting.SPONSOR -> data.setSponsorBlockEnabled(enabled)
            WatchSetting.PROXY -> data.setStreamProxyFallback(enabled)
            WatchSetting.UPDATES -> updates().setAutomatic(enabled)
            else -> {
                data.putString(setting.key, value)
                if (setting == WatchSetting.COLOURS && value == "phone") refreshPhonePalette(app, data)
            }
        }
    }
    suspend fun execute(payload: JSONObject): JSONObject {
        when (payload.optString("operation", "get")) {
            "get" -> Unit
            "set" -> write(WatchSetting.fromKey(payload.getString("key")), payload.getString("value"))
            else -> error("Unknown settings operation.")
        }
        val values = JSONObject()
        WatchSetting.entries.forEach { values.put(it.key, read(it)) }
        return JSONObject().put("settingsVersion", 1).put("values", values)
            .put("phonePalette", !data.getString(PhonePalette.KEY).first().isNullOrBlank())
    }
}
