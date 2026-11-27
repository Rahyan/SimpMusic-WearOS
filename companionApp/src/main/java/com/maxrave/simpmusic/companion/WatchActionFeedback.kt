package com.maxrave.simpmusic.companion

import com.maxrave.common.BridgeAcknowledgement
import com.maxrave.common.WearCompanionBridge

internal fun watchActionFeedback(action: String, reply: BridgeAcknowledgement?): String {
    if (reply == null) return when (action) {
        WearCompanionBridge.ACTION_CATALOG_COMMAND, WearCompanionBridge.ACTION_REMOTE ->
            "No confirmation from watch. The action may have happened. Check the watch before retrying."
        else -> "No confirmation from watch. Reconnect and try again."
    }
    if (!reply.ok && action == WearCompanionBridge.ACTION_CATALOG_COMMAND && reply.message.startsWith("Unsupported action"))
        return "Update the watch app to send music from your phone."
    return reply.message.ifBlank { if (reply.ok) "Watch updated." else "Watch could not apply this command." }
}
