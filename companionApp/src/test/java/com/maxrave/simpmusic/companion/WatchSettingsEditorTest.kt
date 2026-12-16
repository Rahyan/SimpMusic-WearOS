package com.maxrave.simpmusic.companion

import com.maxrave.common.WatchSetting
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WatchSettingsEditorTest {
    private fun defaults() = WatchSetting.entries.associate { it.key to it.default }.toMutableMap()
    private fun reply(values: Map<String, String>) = JSONObject().put("values", JSONObject(values))

    @Test fun anOlderWatchKeepsItsSettingsWithoutOfferingBluetoothHelp() = runBlocking {
        val values = defaults().apply { remove(WatchSetting.BT_ASSIST.key) }
        var requests = 0
        val editor = WatchSettingsEditor(this, "watch") { payload ->
            requests++
            if (payload.optString("operation") == "set") values[payload.getString("key")] = payload.getString("value")
            reply(values)
        }
        try {
            editor.refresh().join()
            assertEquals(values, editor.state.value.confirmed)
            assertFalse(editor.save(WatchSetting.BT_ASSIST, "TRUE").await())
            assertEquals(1, requests)
            assertTrue(editor.save(WatchSetting.SILENCE, "TRUE").await())
            values[WatchSetting.BT_ASSIST.key] = WatchSetting.BT_ASSIST.default
            editor.refresh().join()
            assertEquals("FALSE", editor.state.value.value(WatchSetting.BT_ASSIST))
            assertTrue(editor.save(WatchSetting.BT_ASSIST, "TRUE").await())
        } finally { editor.close() }
    }

    @Test fun thumbChangesBeforeAcknowledgementAndKeepsConfirmedValueSeparate() = runBlocking {
        val values = defaults(); val gate = CompletableDeferred<Unit>()
        val editor = WatchSettingsEditor(this, "watch") { payload ->
            if (payload.optString("operation") == "set") { gate.await(); values[payload.getString("key")] = payload.getString("value") }
            reply(values)
        }
        try {
            editor.refresh().join()
            val saved = editor.save(WatchSetting.SILENCE, "TRUE")
            assertEquals("TRUE", editor.state.value.value(WatchSetting.SILENCE))
            assertEquals("FALSE", editor.state.value.confirmed[WatchSetting.SILENCE.key])
            assertTrue(WatchSetting.SILENCE.key in editor.state.value.pending)
            gate.complete(Unit); assertTrue(saved.await())
            assertEquals("TRUE", editor.state.value.confirmed[WatchSetting.SILENCE.key]); assertTrue(editor.state.value.pending.isEmpty())
        } finally { editor.close() }
    }
    @Test fun rejectionRollsBackTheDisplayedIntentAndRequestsRefresh() = runBlocking {
        val editor = WatchSettingsEditor(this, "watch") { payload ->
            if (payload.optString("operation") == "set") error("Rejected")
            reply(defaults())
        }
        try {
            editor.refresh().join(); assertFalse(editor.save(WatchSetting.SILENCE, "TRUE").await())
            assertEquals("FALSE", editor.state.value.value(WatchSetting.SILENCE)); assertTrue(editor.state.value.pending.isEmpty())
            assertTrue(editor.state.value.error.contains("Refresh from watch"))
        } finally { editor.close() }
    }
    @Test fun queuedWritesStayOrderedWithoutFlashingOtherPendingSwitchesOff() = runBlocking {
        val values = defaults(); val first = CompletableDeferred<Unit>(); val second = CompletableDeferred<Unit>(); val calls = mutableListOf<String>()
        val editor = WatchSettingsEditor(this, "watch") { payload ->
            if (payload.optString("operation") == "set") {
                val key = payload.getString("key"); calls += key
                if (key == WatchSetting.BATTERY.key) first.await() else second.await()
                values[key] = payload.getString("value")
            }
            reply(values)
        }
        try {
            editor.refresh().join()
            val a = editor.save(WatchSetting.BATTERY, "TRUE"); val b = editor.save(WatchSetting.NORMALIZE, "TRUE")
            yield(); assertEquals(listOf(WatchSetting.BATTERY.key), calls)
            first.complete(Unit); assertTrue(a.await())
            assertEquals("TRUE", editor.state.value.value(WatchSetting.NORMALIZE))
            assertEquals("FALSE", editor.state.value.confirmed[WatchSetting.NORMALIZE.key])
            second.complete(Unit); assertTrue(b.await())
            assertEquals(listOf(WatchSetting.BATTERY.key, WatchSetting.NORMALIZE.key), calls)
        } finally { editor.close() }
    }
    @Test fun duplicatePendingTapAndInvalidValueDoNotQueueAnotherWrite() = runBlocking {
        val gate = CompletableDeferred<Unit>(); var count = 0
        val editor = WatchSettingsEditor(this, "watch") { payload ->
            if (payload.optString("operation") == "set") { count++; gate.await() }
            reply(defaults())
        }
        try {
            editor.refresh().join(); val first = editor.save(WatchSetting.BATTERY, "TRUE")
            assertFalse(editor.save(WatchSetting.BATTERY, "FALSE").await())
            assertTrue(runCatching { editor.save(WatchSetting.VOLUME, "999") }.isFailure)
            gate.complete(Unit); first.await(); assertEquals(1, count)
        } finally { editor.close() }
    }
    @Test fun closingAnEditorCancelsItsQueuedRequests() = runBlocking {
        val gate = CompletableDeferred<Unit>(); var writes = 0
        val editor = WatchSettingsEditor(this, "watch-a") { payload ->
            if (payload.optString("operation") == "set") { writes++; gate.await() }
            reply(defaults())
        }
        editor.refresh().join()
        val first = editor.save(WatchSetting.BATTERY, "TRUE"); val second = editor.save(WatchSetting.SILENCE, "TRUE")
        yield(); editor.close(); first.join(); second.join()
        assertTrue(first.isCancelled); assertTrue(second.isCancelled); assertEquals(1, writes)
    }
    @Test fun unchangedReplyIsNotReportedAsASuccessfulWrite() = runBlocking {
        val editor = WatchSettingsEditor(this, "watch") { reply(defaults()) }
        try {
            editor.refresh().join()
            assertFalse(editor.save(WatchSetting.SILENCE, "TRUE").await())
            assertEquals("FALSE", editor.state.value.value(WatchSetting.SILENCE))
            assertTrue(editor.state.value.error.isNotBlank())
        } finally { editor.close() }
    }
}
