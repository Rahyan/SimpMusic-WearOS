package com.maxrave.kotlinytmusicscraper.utils

import android.content.Context
import android.content.pm.PackageManager
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import com.maxrave.common.GuestAssistPreference
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal suspend fun <T> Task<T>.awaitGuestResult(): T? = suspendCancellableCoroutine { pending ->
    addOnCompleteListener { task ->
        if (pending.isActive) pending.resume(if (task.isSuccessful) task.result else null)
    }
}

// A reply may arrive after a settings, network or session change. Recheck before
// spending a network request on validation and again before accepting the result.
internal suspend fun GuestLookup.verifiedReply(
    bytes: ByteArray?,
    allowed: suspend () -> Boolean,
    verify: suspend (PlayerResponse) -> Unit,
): PlayerResponse? {
    if (bytes == null || bytes.isEmpty() || !allowed()) return null
    val response = decode(bytes)
    verify(response)
    return response.takeIf { allowed() }
}

/** A hint only. Late replies have no listener that can mutate the queue or start playback. */
internal class GuestAssist(private val context: Context) {
    suspend fun lookup(
        videoId: String,
        cpn: String,
        locale: YouTubeLocale,
        eligible: () -> Boolean,
        verify: suspend (PlayerResponse) -> Unit,
    ): PlayerResponse? {
        val settings = context.applicationContext as? GuestAssistPreference ?: return null
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)) return null
        suspend fun allowed() = !WatchOfflinePolicy.enabled && settings.bluetoothHelpEnabled() && eligible()
        return try {
            withTimeoutOrNull(8_500L) {
                if (!allowed()) return@withTimeoutOrNull null
                val lookup = GuestLookup(videoId, cpn, locale)
                val phone = withTimeoutOrNull(1_000L) {
                    Wearable.getCapabilityClient(context).getCapability(
                        GuestLookup.CAPABILITY, CapabilityClient.FILTER_REACHABLE,
                    ).awaitGuestResult()?.nodes?.singleOrNull { it.isNearby }
                } ?: return@withTimeoutOrNull null
                if (!allowed()) return@withTimeoutOrNull null
                val bytes = Wearable.getMessageClient(context)
                    .sendRequest(phone.id, GuestLookup.PATH, lookup.request()).awaitGuestResult()
                lookup.verifiedReply(bytes, ::allowed, verify)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Missing Play services, mismatched apps, a stale route or invalid media all use the local player.
            null
        }
    }
}
