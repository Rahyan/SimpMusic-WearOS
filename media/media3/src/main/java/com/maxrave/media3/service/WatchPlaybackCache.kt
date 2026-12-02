package com.maxrave.media3.service

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.maxrave.common.bridgeDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Saved downloads retain their IDs. Stream-cache bytes belong to one encoding and file revision. */
@UnstableApi
object WatchPlaybackCache {
    fun complete(cache: Cache, key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    fun factory(downloads: Cache, streams: Cache, upstream: DataSource.Factory): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(downloads).setCacheWriteDataSinkFactory(null)
            .setCacheKeyFactory { spec ->
                val id = spec.key ?: error("Missing media ID")
                // A partial download may use another quality. Never prepend its bytes to a stream.
                if (complete(downloads, id)) id else "$id:stream-only"
            }
            .setUpstreamDataSourceFactory(CacheDataSource.Factory().setCache(streams)
                .setCacheKeyFactory { spec ->
                    val id = spec.key ?: error("Missing media ID")
                    val url = spec.uri.toString().toHttpUrlOrNull()
                    val itag = url?.queryParameter("itag")?.toIntOrNull()
                    val revision = url?.queryParameter("lmt")?.toLongOrNull()
                    if (itag != null && revision != null) "$id:itag:$itag:lmt:$revision"
                    else "$id:source:${bridgeDigest(spec.uri.toString())}"
                }.setUpstreamDataSourceFactory(upstream))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}
