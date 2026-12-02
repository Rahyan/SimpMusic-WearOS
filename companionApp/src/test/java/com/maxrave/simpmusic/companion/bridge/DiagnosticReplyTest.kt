package com.maxrave.simpmusic.companion.bridge

import org.junit.Assert.*
import org.junit.Test

class DiagnosticReplyTest {
    @Test fun profilesAreRemovedFromPersistedDiagnostics() {
        val raw = """{"requestId":"fixture","action":"music_tools","data":{"selectionRequired":true,"profiles":[{"name":"Private name","identifier":"private@fixture.invalid","id":"opaque"}]}}"""
        val saved = diagnosticReply(raw)
        assertFalse(saved.contains("Private name")); assertFalse(saved.contains("private@fixture.invalid")); assertFalse(saved.contains("opaque"))
        assertTrue(saved.contains("profileCount")); assertTrue(saved.contains("fixture")); assertTrue(raw.contains("private@fixture.invalid"))
    }
    @Test fun normalPlaybackDiagnosticsRemainUsable() { val raw = """{"requestId":"fixture","data":{"volume":50}}"""; assertTrue(diagnosticReply(raw).contains("volume")) }
}
