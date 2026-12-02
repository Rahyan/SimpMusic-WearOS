package com.maxrave.simpmusic.companion.bridge

import org.json.JSONObject

/** Profile details are for the chooser, not copy/share diagnostics. The live reply stays unchanged. */
internal fun diagnosticReply(payload: String): String = runCatching {
    val reply = JSONObject(payload)
    val data = reply.optJSONObject("data")
    data?.optJSONArray("profiles")?.let { profiles ->
        reply.put("data", JSONObject().put("profileCount", profiles.length())
            .put("selectionRequired", data.optBoolean("selectionRequired")))
    }
    reply.toString()
}.getOrDefault(payload)
