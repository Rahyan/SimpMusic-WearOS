package com.maxrave.simpmusic.companion

import com.maxrave.common.WatchSetting
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class WatchSettingsEditState(
    val confirmed: Map<String, String> = emptyMap(),
    val pending: Map<String, String> = emptyMap(),
    val loading: Boolean = true,
    val error: String = "",
) {
    fun value(setting: WatchSetting) = pending[setting.key] ?: confirmed[setting.key] ?: setting.default
}

/** Optimistic intent stays separate from acknowledged values; writes are ordered per selected watch. */
internal class WatchSettingsEditor(parent: CoroutineScope, private val node: String,
    private val request: suspend (JSONObject) -> JSONObject) {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + job)
    private val writes = Mutex()
    private val mutable = MutableStateFlow(WatchSettingsEditState())
    val state = mutable.asStateFlow()

    private fun read(reply: JSONObject): Map<String, String> {
        val values = reply.getJSONObject("values")
        // Earlier watch builds predate Bluetooth playback help. Other fields remain required.
        return WatchSetting.entries.filter { it != WatchSetting.BT_ASSIST || values.has(it.key) }.associate { setting ->
            val value = values.getString(setting.key)
            setting.validate(value)
            setting.key to value
        }
    }

    fun refresh(): Job {
        if (mutable.value.pending.isNotEmpty()) return scope.launch { }
        mutable.update { it.copy(loading = true, error = "") }
        return scope.launch {
            writes.withLock {
                try {
                    check(node.isNotBlank()) { "Connect your watch to change its settings." }
                    val values = read(request(JSONObject()))
                    mutable.update { it.copy(confirmed = values, loading = false) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    mutable.update { it.copy(loading = false, error = error.message ?: "Couldn’t load watch settings.") }
                }
            }
        }
    }

    fun save(setting: WatchSetting, value: String): Deferred<Boolean> {
        setting.validate(value)
        if (!job.isActive || mutable.value.loading || setting.key !in mutable.value.confirmed || setting.key in mutable.value.pending)
            return CompletableDeferred(false)
        // Publish before starting the request, so the switch moves in the tap's own frame.
        mutable.update { it.copy(pending = it.pending + (setting.key to value), error = "") }
        return scope.async {
            try {
                writes.withLock {
                    val values = read(request(JSONObject().put("operation", "set").put("key", setting.key).put("value", value)))
                    check(values[setting.key] == value) { "The watch did not apply this value." }
                    mutable.update { it.copy(confirmed = values, pending = it.pending - setting.key) }
                    true
                }
            } catch (cancelled: CancellationException) {
                mutable.update { it.copy(pending = it.pending - setting.key) }
                throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(pending = it.pending - setting.key,
                    error = "Couldn’t confirm ${setting.title.lowercase()}. Refresh from watch to check its saved value.") }
                false
            }
        }
    }

    fun close() { job.cancel() }
}
