package com.maxrave.media3.service.download

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import coil3.ImageLoader
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.time.LocalDateTime
import java.util.concurrent.Executor

@UnstableApi
internal class DownloadUtils(
    private val context: Context,
    private val playerCache: SimpleCache,
    private val downloadCache: SimpleCache,
    private val dataStoreManager: DataStoreManager,
    private val streamRepository: StreamRepository,
    private val songRepository: SongRepository,
    databaseProvider: DatabaseProvider,
) : DownloadHandler {
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val pendingRemovals = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val removalVersion = java.util.concurrent.atomic.AtomicLong()
    private val downloadMetadataMutex = Mutex()
    private val metadataRecovery by lazy {
        CompletedDownloadRecovery(songRepository, stillComplete = { record ->
            val current = downloadManager.downloadIndex.getDownload(record.id)
            record.id !in pendingRemovals && current != null && current.state == Download.STATE_COMPLETED &&
                current.recoveryIdentity(removalVersion.get()) == record.identity && hasCompleteAudio(current)
        })
    }

    private fun Download.recoveryIdentity(version: Long) =
        "$version:$startTimeMs:$updateTimeMs:${request.uri}:${request.customCacheKey}"

    private fun hasCompleteAudio(download: Download): Boolean {
        val length = if (download.contentLength > 0) download.contentLength else download.bytesDownloaded
        return length > 0 && downloadCache.isCached(download.request.customCacheKey ?: download.request.id, 0, length)
    }

    override suspend fun recoverCompletedDownloads(metadata: suspend () -> List<com.maxrave.domain.data.model.browse.album.Track>, force: Boolean): Int =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val version = removalVersion.get()
            val completed = buildList {
                downloadManager.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { cursor ->
                    while (cursor.moveToNext()) {
                        val file = cursor.download
                        if (file.request.id.startsWith(MERGING_DATA_TYPE.VIDEO) || file.request.id in pendingRemovals || !hasCompleteAudio(file)) continue
                        add(CompletedDownloadRecovery.Audio(file.request.id, file.request.data.toString(Charsets.UTF_8).take(500),
                            file.updateTimeMs, file.recoveryIdentity(version)))
                    }
                }
            }.sortedBy { it.id }
            downloadMetadataMutex.withLock { metadataRecovery.recover(completed, metadata, force) }
        }

    private val isWatch = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH)
    private val downloadFormats = context.getSharedPreferences("watch_download_formats", Context.MODE_PRIVATE)
    private fun needsEncodingRestart(request: DownloadRequest): Boolean = isWatch &&
        !request.id.startsWith(MERGING_DATA_TYPE.VIDEO) && downloadFormats.getInt(request.uri.toString(), 0) == 0 &&
        downloadCache.getCachedSpans(request.customCacheKey ?: request.id).isNotEmpty()
    private val networkFactory = androidx.media3.datasource.DataSource.Factory {
        com.maxrave.media3.service.OnlineDataSource(OkHttpDataSource.Factory(OkHttpClient.Builder().build()).createDataSource())
    }
    // Stream cache bytes may use another encoding. Only the downloader's own cache may resume a watch file.
    private val downloadReadFactory: androidx.media3.datasource.DataSource.Factory = if (isWatch) networkFactory else
        CacheDataSource.Factory().setCache(playerCache).setUpstreamDataSourceFactory(networkFactory)
    private val dataSourceFactory =
        ResolvingDataSource.Factory(downloadReadFactory) { dataSpec ->
            com.maxrave.common.WatchOfflinePolicy.requireOnline()
            val mediaId = dataSpec.key ?: error("No media id")
            Logger.w("Stream", mediaId)
            Logger.w("Stream", mediaId.startsWith(MERGING_DATA_TYPE.VIDEO).toString())
            val length = if (dataSpec.length >= 0) dataSpec.length else 1
            if (!isWatch && (downloadCache.isCached(mediaId, dataSpec.position, length) || playerCache.isCached(mediaId, dataSpec.position, length))) {
                return@Factory dataSpec
            }
            var dataSpecReturn: DataSpec = dataSpec
            runBlocking(Dispatchers.IO) {
                if (isWatch && !mediaId.startsWith(MERGING_DATA_TYPE.VIDEO)) {
                    val quality = com.maxrave.common.DownloadAudioQuality.fromWire(
                        if (dataSpec.uri.scheme == "simpmusic-download") dataSpec.uri.getQueryParameter("quality") else null)
                    val formatKey = dataSpec.uri.toString()
                    val pinned = downloadFormats.getInt(formatKey, 0).takeIf { it > 0 }
                    if (pinned == null && downloadCache.getCachedSpans(mediaId).isNotEmpty()) {
                        throw java.io.IOException("This unfinished download needs to restart. Tap Retry to download it safely.")
                    }
                    val resolved = streamRepository.getDownloadStream(dataStoreManager, mediaId, quality, pinned).lastOrNull()
                        ?: throw java.io.IOException("This recording cannot be downloaded. Retry or choose another version.")
                    check(resolved.itag > 0) { "Download encoding is unavailable" }
                    val oldLength = downloadFormats.getLong("$formatKey:length", -1)
                    val oldModified = downloadFormats.getLong("$formatKey:modified", -1)
                    check(oldLength <= 0 || resolved.contentLength == null || oldLength == resolved.contentLength) { "This recording changed. Remove the partial download and try again." }
                    check(oldModified <= 0 || resolved.lastModified == null || oldModified == resolved.lastModified) { "This recording changed. Remove the partial download and try again." }
                    check(downloadFormats.edit().putInt(formatKey, resolved.itag)
                        .putLong("$formatKey:length", resolved.contentLength ?: oldLength)
                        .putLong("$formatKey:modified", resolved.lastModified ?: oldModified).commit()) { "Couldn’t save download encoding" }
                    dataSpecReturn = dataSpec.withUri(resolved.url.toUri())
                    return@runBlocking
                }
                if (mediaId.contains(MERGING_DATA_TYPE.VIDEO)) {
                    val id = mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
                    streamRepository.getNewFormat(id).lastOrNull()?.let {
                        val videoUrl = it.videoUrl
                        if (videoUrl != null && it.expiredTime > LocalDateTime.now()) {
                            Logger.d("Stream", videoUrl)
                            Logger.w("Stream", "Video from format")
                            val is403Url = streamRepository.is403Url(videoUrl).firstOrNull() != false
                            if (!is403Url) {
                                dataSpecReturn = dataSpec.withUri(videoUrl.toUri())
                                return@runBlocking
                            }
                        }
                    }
                    streamRepository
                        .getStream(
                            dataStoreManager,
                            id,
                            true,
                        ).lastOrNull()
                        ?.let {
                            dataSpecReturn = dataSpec.withUri(it.toUri())
                        }
                } else {
                    streamRepository.getNewFormat(mediaId).lastOrNull()?.let {
                        val audioUrl = it.audioUrl
                        if (audioUrl != null && it.expiredTime > LocalDateTime.now()) {
                            Logger.d("Stream", audioUrl)
                            Logger.w("Stream", "Audio from format")
                            val is403Url = streamRepository.is403Url(audioUrl).firstOrNull() != false
                            if (!is403Url) {
                                dataSpecReturn = dataSpec.withUri(audioUrl.toUri())
                                return@runBlocking
                            }
                        }
                    }
                    streamRepository
                        .getStream(
                            dataStoreManager,
                            mediaId,
                            isVideo = false,
                        ).lastOrNull()
                        ?.let {
                            dataSpecReturn = dataSpec.withUri(it.toUri())
                        }
                }
            }
            return@Factory dataSpecReturn
        }
    val downloadNotificationHelper =
        DownloadNotificationHelper(
            context,
            MusicDownloadService.Companion.CHANNEL_ID,
        )
    val downloadManager: DownloadManager =
        DownloadManager(
            context,
            databaseProvider,
            downloadCache,
            dataSourceFactory,
            Executor(Runnable::run),
        ).apply {
            maxParallelDownloads = if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH)) 2 else 20
            minRetryCount = 3
            if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH)) {
                val policy = if (context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).getBoolean("charging", true))
                    androidx.media3.exoplayer.scheduler.Requirements.NETWORK_UNMETERED or androidx.media3.exoplayer.scheduler.Requirements.DEVICE_CHARGING
                else androidx.media3.exoplayer.scheduler.Requirements.NETWORK
                setRequirements(androidx.media3.exoplayer.scheduler.Requirements(policy or androidx.media3.exoplayer.scheduler.Requirements.DEVICE_STORAGE_NOT_LOW))
            }
            addListener(
                MusicDownloadService.TerminalStateNotificationHelper(
                    context = context,
                    notificationHelper = downloadNotificationHelper,
                    nextNotificationId = MusicDownloadService.NOTIFICATION_ID + 1,
                ),
            )
        }
    private var _downloads = MutableStateFlow<Map<String, Pair<DownloadHandler.Download?, DownloadHandler.Download?>>>(emptyMap())

    // Audio / Video
    override val downloads: StateFlow<Map<String, Pair<DownloadHandler.Download?, DownloadHandler.Download?>>>
        get() = _downloads
    private val _downloadTask = MutableStateFlow<Map<String, Int>>(emptyMap())
    override val downloadTask: StateFlow<Map<String, Int>> get() = _downloadTask
    val downloadingVideoIds = MutableStateFlow<MutableSet<String>>(mutableSetOf())

    /**
     * Use thumbnail to check video or audio
     */
    override suspend fun downloadTrack(
        videoId: String,
        title: String,
        thumbnail: String,
        audioOnly: Boolean,
        automatic: Boolean,
    ) {
        com.maxrave.common.WatchOfflinePolicy.requireOnline()
        pendingRemovals.remove(videoId)
        // A completed index row can outlive missing/corrupt cache spans. Explicit retry must repair it.
        val indexed = kotlinx.coroutines.withContext(Dispatchers.IO) { downloadManager.downloadIndex.getDownload(videoId) }
        val restartEncoding = indexed != null && indexed.state != Download.STATE_COMPLETED && needsEncodingRestart(indexed.request)
        val repairCompleted = indexed?.state == Download.STATE_COMPLETED && videoId !in completedAudioIds()
        // A legacy partial file has no reliable encoding fingerprint. Retain its quality tier, not its bytes.
        val retainedQuality = if (restartEncoding || repairCompleted) com.maxrave.common.DownloadAudioQuality.fromWire(
            indexed?.request?.uri?.getQueryParameter("quality")) else null
        if (restartEncoding || repairCompleted) {
            kotlinx.coroutines.withContext(Dispatchers.Main.immediate) { downloadManager.removeDownload(videoId) }
            kotlinx.coroutines.withTimeout(15_000) {
                while (kotlinx.coroutines.withContext(Dispatchers.IO) { downloadManager.downloadIndex.getDownload(videoId) } != null)
                    kotlinx.coroutines.delay(100)
            }
            com.maxrave.common.WatchOfflinePolicy.requireOnline()
        }
        if (!automatic) com.maxrave.common.WatchOfflineDownloadEvents.onManualDownload?.invoke(videoId)
        var isVideo = false
        if (!audioOnly && dataStoreManager.watchVideoInsteadOfPlayingAudio.first() == DataStoreManager.TRUE) {
            val request = ImageRequest.Builder(context).data(thumbnail).diskCachePolicy(CachePolicy.ENABLED).build()
            val loader = if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH)) context.imageLoader else ImageLoader(context)
            try {
                val image = loader.execute(request).image
                isVideo = image != null && image.height != image.width
            } finally { if (!isWatch) loader.shutdown() }
        }
        val existingRequest = kotlinx.coroutines.withContext(Dispatchers.IO) { downloadManager.downloadIndex.getDownload(videoId)?.request }
        val requestUri = if (isWatch) android.net.Uri.Builder().scheme("simpmusic-download").authority("audio")
            .appendPath(videoId).appendQueryParameter("quality", com.maxrave.common.DownloadAudioQuality.fromWire(
                retainedQuality?.wire ?: context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).getString(com.maxrave.common.DownloadAudioQuality.KEY, null)).wire)
            .appendQueryParameter("request", java.util.UUID.randomUUID().toString()).build() else videoId.toUri()
        // Setting changes apply to new requests. Keep the original profile for pending/retried files.
        val downloadRequest = existingRequest ?: DownloadRequest
                .Builder(videoId, requestUri)
                .setData(title.toByteArray())
                .setCustomCacheKey(videoId)
                .build()
        DownloadService.sendAddDownload(
            context,
            MusicDownloadService::class.java,
            downloadRequest,
            audioOnly && context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH),
        )
        if (isVideo) {
            val id = MERGING_DATA_TYPE.VIDEO + videoId
            val downloadRequestVideo =
                DownloadRequest
                    .Builder(id, id.toUri())
                    .setData("Video $title".toByteArray())
                    .setCustomCacheKey(id)
                    .build()
            DownloadService.sendAddDownload(
                context,
                MusicDownloadService::class.java,
                downloadRequestVideo,
                false,
            )
        }
    }

    override suspend fun completedAudioIds(): Set<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val ready = mutableSetOf<String>()
        downloadManager.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { cursor ->
            while (cursor.moveToNext()) {
                val download = cursor.download
                if (download.request.id.startsWith(MERGING_DATA_TYPE.VIDEO)) continue
                if (download.request.id !in pendingRemovals && hasCompleteAudio(download)) ready.add(download.request.id)
            }
        }
        ready
    }

    override suspend fun resumePendingDownloads() {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        val pending = audioDownloadInventory().values.any { it.state in setOf(
            Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING, Download.STATE_REMOVING) }
        if (pending) kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            DownloadService.sendResumeDownloads(context, MusicDownloadService::class.java,
                context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH))
        }
    }

    override suspend fun audioDownloadInventory(): Map<String, DownloadHandler.AudioDownload> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            buildMap {
                downloadManager.downloadIndex.getDownloads().use { cursor ->
                    while (cursor.moveToNext()) {
                        val value = cursor.download
                        if (!value.request.id.startsWith(MERGING_DATA_TYPE.VIDEO)) {
                            put(value.request.id, DownloadHandler.AudioDownload(value.state, value.bytesDownloaded, value.contentLength, value.updateTimeMs))
                        }
                    }
                }
            }
        }

    override suspend fun setDownloadsSuspended(suspended: Boolean, retryIds: Set<String>) {
        val retries = if (suspended) emptyList() else kotlinx.coroutines.withContext(Dispatchers.IO) {
            retryIds.mapNotNull { downloadManager.downloadIndex.getDownload(it)?.takeIf { value -> value.state == Download.STATE_FAILED }?.request }
        }
        val repairs = retries.filter(::needsEncodingRestart)
        if (!suspended && !com.maxrave.common.WatchOfflinePolicy.enabled) repairs.forEach { request ->
            downloadTrack(request.id, request.data.toString(Charsets.UTF_8), "", audioOnly = true, automatic = true)
        }
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            if (suspended) downloadManager.pauseDownloads() else if (!com.maxrave.common.WatchOfflinePolicy.enabled) {
                retries.filterNot { it in repairs }.forEach { downloadManager.addDownload(it) }
                downloadManager.resumeDownloads()
                if (audioDownloadInventory().values.any { it.state in setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING) })
                    DownloadService.sendResumeDownloads(context, MusicDownloadService::class.java, true)
            }
        }
    }

    override suspend fun setWatchDownloadPolicy(chargingOnly: Boolean) {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            check(context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE)
                .edit().putBoolean("charging", chargingOnly).commit())
        }
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            val flags = if (chargingOnly) androidx.media3.exoplayer.scheduler.Requirements.NETWORK_UNMETERED or
                androidx.media3.exoplayer.scheduler.Requirements.DEVICE_CHARGING else androidx.media3.exoplayer.scheduler.Requirements.NETWORK
            val storage = if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_WATCH))
                androidx.media3.exoplayer.scheduler.Requirements.DEVICE_STORAGE_NOT_LOW else 0
            downloadManager.setRequirements(androidx.media3.exoplayer.scheduler.Requirements(flags or storage))
        }
        com.maxrave.common.WatchOfflineDownloadEvents.onPolicyChanged?.invoke()
    }

    override fun removeDownload(videoId: String) {
        pendingRemovals.add(videoId)
        removalVersion.incrementAndGet()
        DownloadService.sendRemoveDownload(
            context,
            MusicDownloadService::class.java,
            videoId,
            false,
        )
        val id = MERGING_DATA_TYPE.VIDEO + videoId
        DownloadService.sendRemoveDownload(
            context,
            MusicDownloadService::class.java,
            id,
            false,
        )
    }

    override fun removeAllDownloads() {
        pendingRemovals.addAll(_downloads.value.keys)
        removalVersion.incrementAndGet()
        // Publish deletion only after Media3 confirms each native request was removed.
        downloadManager.removeAllDownloads()
    }

    init {
        coroutineScope.launch {
            downloads.collect { download ->
                // Reconcile absence in this same collector, after any older database writes.
                // A removed native request must not leave its last REMOVING/progress state behind.
                val removed = _downloadTask.value.keys - download.keys
                for (videoId in removed) {
                    downloadMetadataMutex.withLock {
                        songRepository.updateDownloadState(videoId, DownloadState.STATE_NOT_DOWNLOADED)
                    }
                    _downloadTask.update { it - videoId }
                    downloadingVideoIds.update { it.toMutableSet().apply { remove(videoId) } }
                }
                download.forEach {
                    val videoId = it.key
                    val audio = it.value.first?.state
                    val video = it.value.second?.state
                    val combineState =
                        when (audio to video) {
                            null to null -> DownloadState.STATE_NOT_DOWNLOADED
                            Download.STATE_COMPLETED to Download.STATE_COMPLETED -> DownloadState.STATE_DOWNLOADED
                            Download.STATE_FAILED to Download.STATE_FAILED -> DownloadState.STATE_NOT_DOWNLOADED
                            Download.STATE_QUEUED to Download.STATE_QUEUED -> DownloadState.STATE_PREPARING
                            Download.STATE_COMPLETED to null -> DownloadState.STATE_DOWNLOADED
                            Download.STATE_FAILED to null -> DownloadState.STATE_NOT_DOWNLOADED
                            Download.STATE_QUEUED to null -> DownloadState.STATE_PREPARING
                            null to Download.STATE_COMPLETED -> DownloadState.STATE_DOWNLOADING
                            null to Download.STATE_QUEUED -> DownloadState.STATE_PREPARING
                            null to Download.STATE_FAILED -> DownloadState.STATE_NOT_DOWNLOADED
                            else -> DownloadState.STATE_DOWNLOADING
                        }
                    _downloadTask.update {
                        it.toMutableMap().apply {
                            set(videoId, combineState)
                        }
                    }
                    when (combineState) {
                        DownloadState.STATE_DOWNLOADED -> {
                            downloadingVideoIds.update {
                                it.toMutableSet().apply {
                                    remove(videoId)
                                }
                            }
                            // Other download progress must not rewrite completion dates for ready songs.
                            if (songRepository.getSongById(videoId).first()?.downloadState != DownloadState.STATE_DOWNLOADED)
                                songRepository.updateDownloadState(videoId, DownloadState.STATE_DOWNLOADED)
                        }
                        DownloadState.STATE_DOWNLOADING -> {
                            downloadingVideoIds.update { it.toMutableSet().apply { add(videoId) } }
                            songRepository.updateDownloadState(videoId, DownloadState.STATE_DOWNLOADING)
                        }
                        DownloadState.STATE_NOT_DOWNLOADED -> {
                            downloadingVideoIds.update {
                                it.toMutableSet().apply {
                                    remove(videoId)
                                }
                            }
                            downloadMetadataMutex.withLock {
                                songRepository.updateDownloadState(videoId, DownloadState.STATE_NOT_DOWNLOADED)
                            }
                        }
                        DownloadState.STATE_PREPARING -> {
                            songRepository.updateDownloadState(videoId, DownloadState.STATE_PREPARING)
                        }
                    }
                    if (audio == null && video == null) {
                        // Keep a terminal event until the collector has persisted it, including
                        // removals received before its first progress snapshot was published.
                        _downloads.update { current -> if (current[videoId] == (null to null)) current - videoId else current }
                        _downloadTask.update { it - videoId }
                        pendingRemovals.remove(videoId)
                    }
                }
            }
        }

        // Pair Audio and Video
        val result = mutableMapOf<String, Pair<DownloadHandler.Download?, DownloadHandler.Download?>>()
        val cursor = downloadManager.downloadIndex.getDownloads()
        while (cursor.moveToNext()) {
            val id = cursor.download.request.id
            val isVideo = id.contains(MERGING_DATA_TYPE.VIDEO)
            val songId =
                if (id.startsWith(MERGING_DATA_TYPE.VIDEO)) {
                    id.removePrefix(MERGING_DATA_TYPE.VIDEO)
                } else {
                    id
                }
            result[songId] =
                if (isVideo) {
                    result[songId]?.copy(second = DownloadHandler.Download(cursor.download.state))
                        ?: Pair(null, DownloadHandler.Download(cursor.download.state))
                } else {
                    result[songId]?.copy(first = DownloadHandler.Download(cursor.download.state))
                        ?: Pair(DownloadHandler.Download(cursor.download.state), null)
                }
        }
        _downloads.value = result
        downloadManager.addListener(
            object : DownloadManager.Listener {
                override fun onDownloadChanged(
                    downloadManager: DownloadManager,
                    download: Download,
                    finalException: Exception?,
                ) {
                    download.request.id.let { id ->
                        var isVideo = false
                        val songId =
                            if (id.startsWith(MERGING_DATA_TYPE.VIDEO)) {
                                isVideo = true
                                id.removePrefix(MERGING_DATA_TYPE.VIDEO)
                            } else {
                                id
                            }
                        _downloads.update { map ->
                            map.toMutableMap().apply {
                                val current = map.getOrDefault(songId, null)
                                if (isVideo) {
                                    set(
                                        songId,
                                        current?.copy(second = DownloadHandler.Download(download.state))
                                            ?: Pair(null, DownloadHandler.Download(download.state)),
                                    )
                                } else {
                                    set(
                                        songId,
                                        current?.copy(first = DownloadHandler.Download(download.state))
                                            ?: Pair(DownloadHandler.Download(download.state), null),
                                    )
                                }
                            }
                        }
                        when (download.state) {
                            Download.STATE_COMPLETED -> {
                                playerCache.removeResource(id)
                            }

                            else -> {
                            }
                        }
                    }
                }

                override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                    val id = download.request.id
                    val isVideo = id.startsWith(MERGING_DATA_TYPE.VIDEO)
                    val songId = if (isVideo) id.removePrefix(MERGING_DATA_TYPE.VIDEO) else id
                    _downloads.update { map ->
                        map.toMutableMap().apply {
                            val current = map[songId] ?: (null to null)
                            put(songId, if (isVideo) current.copy(second = null) else current.copy(first = null))
                        }
                    }
                    val remaining = _downloads.value[songId]
                    if (remaining == null || remaining.first == null && remaining.second == null) pendingRemovals.remove(songId)
                }
            },
        )
    }
}
