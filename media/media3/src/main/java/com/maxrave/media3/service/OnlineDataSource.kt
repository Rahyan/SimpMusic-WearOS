package com.maxrave.media3.service

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.maxrave.common.WatchOfflinePolicy
import java.io.IOException

/** Guard both new requests and reads from an upstream opened before offline mode was enabled. */
internal class OnlineDataSource(private val upstream: DataSource) : DataSource by upstream {
    private fun checkOnline() {
        if (WatchOfflinePolicy.enabled) throw IOException("Online access is paused in offline mode")
    }
    override fun open(dataSpec: DataSpec): Long { checkOnline(); return upstream.open(dataSpec) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        checkOnline(); return upstream.read(buffer, offset, length)
    }
}
