package com.maxrave.kotlinytmusicscraper.utils

import java.security.MessageDigest

/** Fixed fields only: no URLs, cookies, visitor identifiers, playback nonces or response text. */
internal fun newPipeTransportSummary(body: String, reply: String, httpCode: Int, agent: String): String {
    fun field(text: String, name: String, pattern: String) =
        Regex("\"${Regex.escape(name)}\"\\s*:\\s*\"($pattern)\"").find(text)?.groupValues?.get(1).orEmpty()
    val request = body.take(32_768)
    val statusStart = reply.indexOf("\"playabilityStatus\"")
    val statusObject = if (statusStart < 0) "" else reply.substring(statusStart, minOf(reply.length, statusStart + 4096))
    val status = field(statusObject, "status", "[A-Z_]{1,40}").ifEmpty { "MISSING" }
    val reason = field(statusObject, "reason", "[^\"\\r\\n]{0,1000}").lowercase()
    val category = when {
        status == "OK" -> "OK"
        "invalid" in reason || "parameter" in reason -> "INVALID_REQUEST"
        "bot" in reason -> "BOT_CHALLENGE"
        "app" in reason || "client" in reason || "latest version" in reason -> "CLIENT_REJECTED"
        "country" in reason || "region" in reason -> "REGION"
        "age" in reason || "inappropriate" in reason -> "AGE"
        "private" in reason -> "PRIVATE"
        "sign in" in reason -> "SIGN_IN"
        "available" in reason -> "UNAVAILABLE"
        reason.isEmpty() -> "MISSING"
        else -> "OTHER"
    }
    fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    val agentHash = hash(agent)
    val video = field(request, "videoId", "[A-Za-z0-9_-]{1,80}")
    val visitorLength = field(request, "visitorData", "[A-Za-z0-9_%=-]{1,4096}").length
    return "http=$httpCode client=${field(request, "clientName", "[A-Z_]{1,40}")} version=${field(request, "clientVersion", "[0-9.]{1,40}")} " +
        "os=${field(request, "osName", "[A-Za-z]{1,20}")} osVersion=${field(request, "osVersion", "[A-Za-z0-9._-]{1,40}")} " +
        "gl=${field(request, "gl", "[A-Z]{2}")} hl=${field(request, "hl", "[A-Za-z_-]{1,16}")} " +
        "visitorLength=$visitorLength videoLength=${video.length} videoHash=${hash(video)} bodyBytes=${body.toByteArray().size} agentHash=$agentHash status=$status reason=$category"
}
