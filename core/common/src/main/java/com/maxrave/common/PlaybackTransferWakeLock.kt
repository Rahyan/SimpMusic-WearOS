package com.maxrave.common

import android.content.Context
import android.os.PowerManager

/** Only holds the CPU for a bounded transfer operation, never for a remote-control screen. */
suspend fun <T> withPlaybackTransferWakeLock(context: Context, block: suspend () -> T): T {
    val manager = context.applicationContext.getSystemService(PowerManager::class.java)
    val lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:PlaybackTransfer")
    lock.setReferenceCounted(false)
    lock.acquire(180_000)
    return try { block() } finally { if (lock.isHeld) lock.release() }
}
