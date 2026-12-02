package com.maxrave.common

import android.content.Context
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume

suspend fun requestPlaybackDevice(context: Context, node: String, action: String, payload: JSONObject = JSONObject(), timeoutMs: Long = 15_000): BridgeAcknowledgement? {
    require(node.isNotBlank()) { "Connect the other device first." }
    val id = UUID.randomUUID().toString()
    val body = JSONObject().put("protocolVersion", WearCompanionBridge.PROTOCOL_VERSION).put("requestId", id)
        .put("action", action).put("payload", payload).toString().toByteArray(Charsets.UTF_8)
    require(body.size <= 100_000) { "This queue page is too large to send." }
    return BridgeRequests.sendAndAwait(node, id, action, timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            Wearable.getMessageClient(context.applicationContext).sendMessage(node, WearCompanionBridge.PATH_REQUEST, body)
                .addOnSuccessListener { if (continuation.isActive) continuation.resume(true) }
                .addOnFailureListener { if (continuation.isActive) continuation.resume(false) }
        }
    }
}

fun remoteHandoffPeer(context: Context, node: String): HandoffPeer {
    val app = context.applicationContext
    return HandoffPeer { payload ->
        val timeout = when (payload.optString("operation")) { "prepare" -> 55_000L; "begin", "capture" -> 30_000L; else -> 15_000L }
        val reply = requestPlaybackDevice(app, node, PlaybackHandoff.ACTION, payload, timeout)
            ?: throw HandoffException("The other device did not confirm this step. Check the connection and try again.")
        check(reply.ok) {
            if (reply.message.startsWith("Unsupported action")) "Update both apps to transfer playback."
            else reply.message.ifBlank { "The other device could not prepare playback." }
        }
        JSONObject(checkNotNull(reply.data) { "The other device returned an incomplete response." })
    }
}
