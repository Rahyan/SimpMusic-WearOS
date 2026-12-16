package com.maxrave.kotlinytmusicscraper.utils

import org.junit.Assert.*
import org.junit.Test

class NewPipeTransportSummaryTest {
    @Test fun diagnosticsKeepWireContextWithoutSecretsOrServerText() {
        val summary = newPipeTransportSummary("""{"context":{"client":{"clientName":"VISIONOS","clientVersion":"1.02","visitorData":"private-visitor"}},"cpn":"private-nonce","cookie":"private-cookie"}""",
            """{"playabilityStatus":{"status":"ERROR","reason":"This content is not available on this app: https://example.org/?token=private-token"}}""", 200, "private-agent")
        assertTrue(summary.contains("client=VISIONOS")); assertTrue(summary.contains("status=ERROR"))
        assertTrue(summary.contains("reason=CLIENT_REJECTED"))
        listOf("private-visitor", "private-nonce", "private-cookie", "private-token", "private-agent", "https://", "This content").forEach { assertFalse(summary.contains(it)) }
    }
    @Test fun aPlayerStatusCannotBeConfusedWithAnUnrelatedResponseStatus() {
        assertTrue(newPipeTransportSummary("{}", """{"other":{"status":"ERROR"},"playabilityStatus":{"status":"OK"}}""", 200, "agent").contains("status=OK"))
        assertTrue(newPipeTransportSummary("{}", "{}", 500, "agent").contains("status=MISSING"))
    }
}
