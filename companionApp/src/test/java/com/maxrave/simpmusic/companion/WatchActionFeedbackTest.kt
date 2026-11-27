package com.maxrave.simpmusic.companion

import com.maxrave.common.BridgeAcknowledgement
import com.maxrave.common.WearCompanionBridge
import org.junit.Assert.*
import org.junit.Test

class WatchActionFeedbackTest {
    @Test fun unacknowledgedMutationsMayAlreadyHaveHappened() {
        listOf(WearCompanionBridge.ACTION_CATALOG_COMMAND, WearCompanionBridge.ACTION_REMOTE).forEach { action ->
            val message = watchActionFeedback(action, null)
            assertTrue(message.contains("may have happened"))
            assertTrue(message.contains("Check the watch before retrying"))
            assertFalse(message.contains("Reconnect and try again"))
        }
    }

    @Test fun sessionTransfersRetainTheirRetryGuidance() {
        assertEquals("No confirmation from watch. Reconnect and try again.",
            watchActionFeedback(WearCompanionBridge.ACTION_SYNC_SESSION, null))
    }

    @Test fun unsupportedCatalogueCommandsExplainTheWatchUpdate() {
        val reply = BridgeAcknowledgement(false, "Unsupported action: catalog_command")
        assertEquals("Update the watch app to send music from your phone.",
            watchActionFeedback(WearCompanionBridge.ACTION_CATALOG_COMMAND, reply))
    }

    @Test fun appliedAndRejectedMessagesStayDistinct() {
        val rejected = BridgeAcknowledgement(false, "This queue cannot be edited.")
        assertEquals(rejected.message, watchActionFeedback(WearCompanionBridge.ACTION_CATALOG_COMMAND, rejected))
        assertEquals("Watch updated.", watchActionFeedback(WearCompanionBridge.ACTION_REMOTE, BridgeAcknowledgement(true, "")))
        assertEquals("Watch could not apply this command.",
            watchActionFeedback(WearCompanionBridge.ACTION_REMOTE, BridgeAcknowledgement(false, "")))
    }
}
