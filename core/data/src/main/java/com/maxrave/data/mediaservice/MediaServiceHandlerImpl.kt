package com.maxrave.data.mediaservice

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.os.IBinder
import android.widget.Toast
import com.maxrave.common.ASC
import com.maxrave.common.Config.ALBUM_CLICK
import com.maxrave.common.Config.PLAYLIST_CLICK
import com.maxrave.common.Config.RADIO_CLICK
import com.maxrave.common.Config.RECOVER_TRACK_QUEUE
import com.maxrave.common.Config.SHARE
import com.maxrave.common.Config.SONG_CLICK
import com.maxrave.common.Config.VIDEO_CLICK
import com.maxrave.common.DESC
import com.maxrave.common.LOCAL_PLAYLIST_ID
import com.maxrave.common.LOCAL_PLAYLIST_ID_SAVED_QUEUE
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.R
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.mediaService.SponsorSkipSegments
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.data.player.GenericTracks
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.data.player.PlayerError
import com.maxrave.common.PlaybackFailure
import com.maxrave.common.StreamFailureReason
import com.maxrave.domain.extension.isVideo
import com.maxrave.domain.extension.toGenericMediaItem
import com.maxrave.domain.extension.toSongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.FALSE
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.NowPlayingTrackState
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.AddToQueueBlock
import com.maxrave.domain.mediaservice.handler.addToQueueBlock
import com.maxrave.domain.mediaservice.handler.RadioQueueTrim
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.handler.SleepTimerState
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.mediaservice.player.MediaPlayerListener
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.utils.FilterState
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.connectArtists
import com.maxrave.domain.utils.toArrayListTrack
import com.maxrave.domain.utils.toListName
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.logger.Logger
import com.maxrave.media3.di.setServiceActivitySession
import com.maxrave.media3.di.startService
import com.maxrave.media3.di.stopService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.maxrave.data.playback.ListeningTrack
import com.maxrave.data.playback.collectCurrentSongMetadata
import com.maxrave.data.playback.runCurrentTrackSetting
import com.maxrave.data.playback.reportingStartMilestones
import com.maxrave.data.playback.WatchTimeSchedule
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import kotlin.math.pow

private val TAG = "Media3ServiceHandlerImpl"

internal class MediaServiceHandlerImpl(
    inputPlayer: MediaPlayerInterface,
    private val context: Context,
    private val dataStoreManager: DataStoreManager,
    private val songRepository: SongRepository,
    private val streamRepository: StreamRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val coroutineScope: CoroutineScope,
    private val updateWidget: (GenericMediaItem?) -> Unit,
    private val updatePlayStatusForWidget: (Context, Boolean) -> Unit,
    private val setNotificationLayout: (liked: Boolean, isShuffle: Boolean, repeatState: RepeatState) -> Unit,
    private val pushPlayerError: (s: PlayerError) -> Unit,
    private val allowStartupRestore: Boolean = true,
) : MediaPlayerHandler,
    MediaPlayerListener {
    override val player: MediaPlayerInterface = inputPlayer

    private val _simpleMediaState = MutableStateFlow<SimpleMediaState>(SimpleMediaState.Initial)
    override val simpleMediaState: StateFlow<SimpleMediaState> = _simpleMediaState.asStateFlow()
    private val _playbackFailure = MutableStateFlow<PlaybackFailure?>(null)
    override val playbackFailure: StateFlow<PlaybackFailure?> = _playbackFailure.asStateFlow()

    private val _nowPlaying = MutableStateFlow<GenericMediaItem?>(player.currentMediaItem)
    override val nowPlaying: StateFlow<GenericMediaItem?> = _nowPlaying.asStateFlow()

    private val _queueData =
        MutableStateFlow<QueueData>(
            QueueData(
                queueState = QueueData.StateSource.STATE_CREATED,
                data = QueueData.Data(),
            ),
        )
    override val queueData = _queueData.asStateFlow()

    private val _controlState =
        MutableStateFlow<ControlState>(
            ControlState(
                isPlaying = player.isPlaying,
                isShuffle = player.shuffleModeEnabled,
                repeatState =
                    when (player.repeatMode) {
                        PlayerConstants.REPEAT_MODE_ONE -> RepeatState.One
                        PlayerConstants.REPEAT_MODE_ALL -> RepeatState.All
                        PlayerConstants.REPEAT_MODE_OFF -> RepeatState.None
                        else -> {
                            RepeatState.None
                        }
                    },
                isLiked = false,
                isNextAvailable = player.hasNextMediaItem(),
                isPreviousAvailable = player.hasPreviousMediaItem(),
                isCrossfading = false,
            ),
        )

    override val controlState: StateFlow<ControlState> = _controlState.asStateFlow()

    private val _nowPlayingState = MutableStateFlow<NowPlayingTrackState>(NowPlayingTrackState.initial())
    override val nowPlayingState: StateFlow<NowPlayingTrackState> = _nowPlayingState.asStateFlow()

    private val _sleepTimerState = MutableStateFlow<SleepTimerState>(SleepTimerState(false, 0))
    override val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    // SponsorBlock skip segments
    private val _skipSegments: MutableStateFlow<List<SponsorSkipSegments>?> = MutableStateFlow<List<SponsorSkipSegments>?>(null)
    override val skipSegments: StateFlow<List<SponsorSkipSegments>?> = _skipSegments.asStateFlow()

    private val _format: MutableStateFlow<NewFormatEntity?> = MutableStateFlow<NewFormatEntity?>(null)
    override val format: StateFlow<NewFormatEntity?> = _format.asStateFlow()

    private val _currentSongIndex: MutableStateFlow<Int> = MutableStateFlow(player.currentMediaItemIndex)
    override val currentSongIndex: StateFlow<Int> = _currentSongIndex.asStateFlow()
    private val isWatchDevice = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
    private val boundedPlaybackWork = isWatchDevice || context.applicationContext is com.maxrave.common.EmbeddedPlaybackClient
    private val maxAutoStreamRetries = if (isWatchDevice) 3 else 1
    private var autoRetryMediaId: String? = null
    private var autoRetryCount = 0
    private var autoRetryJob: Job? = null
    private var resolvingUiHoldUntilMs: Long = 0L

    // List of Specific variables

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var secondLoudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessSessionId = PlayerConstants.AUDIO_SESSION_ID_UNSET
    private val equalizerSession = com.maxrave.common.AudioEffectSession()

    @Volatile private var endlessQueueEnabled = false

    override val addToQueueBlock: StateFlow<AddToQueueBlock?> = combine(_queueData, dataStoreManager.endlessQueue) { queue, setting ->
        queue.addToQueueBlock(setting == TRUE)
    }.stateIn(coroutineScope, SharingStarted.Eagerly, null)
    private var queueGeneration = 0L
    override val queueEpoch: Long get() = queueGeneration
    private var released = false
    private var trimmingRadio = false
    private val saveQueueMutex = Mutex()
    private var savePlaybackEnabled = false
    @Volatile private var killServiceOnExit = false
    private var skipSilent = false

    private var normalizeVolume = false

    private var listeningOccurrence = 0L
    private var reportingSeekGeneration = 0L
    private val listeningTrack = MutableStateFlow(player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }
        ?.let { ListeningTrack(it.removePrefix(MERGING_DATA_TYPE.VIDEO), listeningOccurrence) })
    private var segmentsTrack: ListeningTrack? = null

    private var volumeNormalizationJob: Job? = null

    private var sleepTimerJob: Job? = null

    private var getSkipSegmentsJob: Job? = null

    private var progressJob: Job? = null

    private var bufferedJob: Job? = null

    private var updateNotificationJob: Job? = null

    private var toggleLikeJob: Job? = null

    private var loadJob: Job? = null

    private var songEntityJob: Job? = null

    private var jobWatchtime: Job? = null

    private var getDataOfNowPlayingTrackStateJob: Job? = null
    private var metadataGeneration = 0L

    // The injected SERVICE_SCOPE is shared. Own preference collectors separately so release does not leak jobs or cancel that shared scope.
    private val settingsJob = SupervisorJob(coroutineScope.coroutineContext[Job])
    private val settingsScope = CoroutineScope(coroutineScope.coroutineContext + settingsJob)

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

    private fun fromListIntToString(list: List<Int>?): String? = list?.let { json.encodeToString(list) }

    private fun fromStringToListInt(value: String?): List<Int>? =
        try {
            value?.let { json.decodeFromString<List<Int>>(it) }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

    //
    init {
        settingsScope.launch { dataStoreManager.endlessQueue.collect { endlessQueueEnabled = it == TRUE } }
        if (boundedPlaybackWork) settingsScope.launch {
            kotlinx.coroutines.flow.combine(dataStoreManager.sponsorBlockEnabled, dataStoreManager.sendBackToGoogle,
                com.maxrave.common.WatchOfflinePolicy.changes) { sponsor, history, offline ->
                !offline && (sponsor == TRUE || history == TRUE)
            }.collect { com.maxrave.common.WatchPlaybackWork.preciseTimingRequired = it }
        }
        player.addListener(this)
        if (!isWatchDevice && boundedPlaybackWork) settingsScope.launch {
            combine(dataStoreManager.getString(com.maxrave.common.KEY_PHONE_AUDIO_OFFLOAD),
                dataStoreManager.skipSilent, dataStoreManager.normalizeVolume) { offload, silence, normalization ->
                offload == TRUE && silence != TRUE && normalization != TRUE
            }.distinctUntilChanged().collect { player.setAudioOffloadEnabled(it) }
        }
        sleepTimerJob = Job()
        volumeNormalizationJob = Job()
        updateNotificationJob = Job()
        toggleLikeJob = Job()
        loadJob = Job()
        songEntityJob = Job()
        _nowPlaying.value = player.currentMediaItem
        settingsScope.launch {
            dataStoreManager.skipSilent.collect {
                skipSilent = it == TRUE
                player.skipSilenceEnabled = skipSilent
            }
        }
        settingsScope.launch {
            dataStoreManager.normalizeVolume.collect {
                normalizeVolume = it == TRUE
                mayBeNormalizeVolume()
            }
        }
        settingsScope.launch { dataStoreManager.saveStateOfPlayback.collect { savePlaybackEnabled = it == TRUE } }
        settingsScope.launch { dataStoreManager.killServiceOnExit.collect { killServiceOnExit = it == TRUE } }
        settingsScope.launch {
            val generation = queueGeneration
            if (dataStoreManager.saveStateOfPlayback.first() == TRUE) {
                val shuffle = dataStoreManager.shuffleKey.first() == TRUE
                val repeat = dataStoreManager.repeatKey.first()
                if (!released && queueGeneration == generation && player.mediaItemCount == 0) {
                    player.shuffleModeEnabled = shuffle
                    player.repeatMode = when (repeat) {
                        DataStoreManager.REPEAT_ONE -> PlayerConstants.REPEAT_MODE_ONE
                        DataStoreManager.REPEAT_ALL -> PlayerConstants.REPEAT_MODE_ALL
                        else -> PlayerConstants.REPEAT_MODE_OFF
                    }
                }
            }
            if (allowStartupRestore) mayBeRestoreQueue()
        }
        getSkipSegmentsJob = settingsScope.launch { observeSponsorSegments() }
        settingsScope.launch {
            val skipSegmentsJob =
                launch {
                    simpleMediaState
                        .filter { it is SimpleMediaState.Progress }
                        .map {
                            val current = (it as SimpleMediaState.Progress).progress
                            val duration = player.duration
                            if (duration > 0L) {
                                (current.toFloat() / player.duration) * 100
                            } else {
                                -1f
                            }
                        }.filter { it >= 0f }
                        .distinctUntilChanged()
                        .collect { current ->
                            if (!released && !com.maxrave.common.WatchOfflinePolicy.enabled &&
                                dataStoreManager.sponsorBlockEnabled.first() == TRUE && segmentsTrack == listeningTrack.value) {
                                if (player.duration > 0L) {
                                    val skipSegments = skipSegments.value
                                    val listCategory = dataStoreManager.getSponsorBlockCategories()
                                    if (skipSegments != null) {
                                        for (skip in skipSegments) {
                                            if (listCategory.contains(skip.category)) {
                                                val firstPart = ((skip.segment[0] / skip.videoDuration) * 100).toFloat()
                                                val secondPart =
                                                    ((skip.segment[1] / skip.videoDuration) * 100).toFloat()
                                                if (current in firstPart..secondPart) {
                                                    Logger.w(TAG, "Seek to $secondPart")
                                                    Logger.d(TAG, "Seek to Cr: $current, First: $firstPart, Second: $secondPart")
                                                    skipSegment((secondPart * player.duration).toLong() / 100)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                }
            val playbackJob = launch { observePlaybackReporting() }
            jobWatchtime = playbackJob
            val playbackSpeedPitchJob =
                launch {
                    combine(dataStoreManager.playbackSpeed, dataStoreManager.pitch) { speed, pitch ->
                        Pair(speed, pitch)
                    }.collectLatest { pair ->
                        Logger.w(TAG, "Playback speed: ${pair.first}, Pitch: ${pair.second}")
                        player.playbackParameters =
                            GenericPlaybackParameters(
                                pair.first,
                                2f.pow(pair.second.toFloat() / 12),
                            )
                        Logger.w(TAG, "Playback current speed: ${player.playbackParameters.speed}, Pitch: ${player.playbackParameters.pitch}")
                    }
                }
            skipSegmentsJob.join()
            playbackJob.join()
            playbackSpeedPitchJob.join()
        }
    }

    private fun cancelMetadataObservation() {
        metadataGeneration++
        getDataOfNowPlayingTrackStateJob?.cancel()
        getDataOfNowPlayingTrackStateJob = null
        songEntityJob?.cancel()
        songEntityJob = null
    }

    private fun getDataOfNowPlayingState(mediaItem: GenericMediaItem) {
        cancelMetadataObservation()
        val generation = metadataGeneration
        fun isCurrentMetadata() = !released && metadataGeneration == generation && player.currentMediaItem?.mediaId == mediaItem.mediaId
        val videoId =
            if (mediaItem.isVideo()) {
                mediaItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
            } else {
                mediaItem.mediaId
            }
        val track =
            queueData.value.data.listTracks
                ?.find { it.videoId == videoId }
        _nowPlayingState.update {
            it.copy(
                mediaItem = mediaItem,
                track = track,
            )
        }
        updateWidget(mediaItem)
        _format.value = null
        _skipSegments.value = null
        getDataOfNowPlayingTrackStateJob =
            coroutineScope.launch {
                suspend fun ensureCurrentMetadata() {
                    currentCoroutineContext().ensureActive()
                    if (!isCurrentMetadata()) throw kotlinx.coroutines.CancellationException("Metadata owner changed")
                }
                ensureCurrentMetadata()
                Logger.w(TAG, "getDataOfNowPlayingState: $videoId")
                songRepository.getSongById(videoId).cancellable().singleOrNull().let { songEntity ->
                    ensureCurrentMetadata()
                    if (songEntity != null) {
                        _controlState.update { it.copy(isLiked = songEntity.liked) }
                        var thumbUrl =
                            track?.thumbnails?.lastOrNull()?.url
                                ?: "https://i.ytimg.com/vi/${songEntity.videoId}/maxresdefault.jpg"
                        if (thumbUrl.contains("w120")) {
                            thumbUrl = Regex("([wh])120").replace(thumbUrl, "$1544")
                        }
                        if (songEntity.thumbnails != thumbUrl) {
                            songRepository.updateThumbnailsSongEntity(thumbUrl, songEntity.videoId).singleOrNull()?.let {
                                Logger.w(TAG, "getDataOfNowPlayingState: Updated thumbs $it")
                            }
                            ensureCurrentMetadata()
                        }
                        songRepository.updateSongInLibrary(LocalDateTime.now(), songEntity.videoId).singleOrNull().let {
                            Logger.w(TAG, "getDataOfNowPlayingState: $it")
                        }
                        ensureCurrentMetadata()
                        songRepository.updateListenCount(songEntity.videoId)
                        ensureCurrentMetadata()
                    } else {
                        _controlState.update { it.copy(isLiked = false) }
                        songRepository
                            .insertSong(
                                track?.toSongEntity() ?: mediaItem.toSongEntity(),
                            ).singleOrNull()
                            ?.let {
                                Logger.w(TAG, "getDataOfNowPlayingState: $it")
                            }
                        ensureCurrentMetadata()
                    }
                    ensureCurrentMetadata()
                    Logger.w(TAG, "getDataOfNowPlayingState: $songEntity")
                    Logger.w(TAG, "getDataOfNowPlayingState: $track")
                    _nowPlayingState.update {
                        it.copy(
                            songEntity = songEntity ?: track?.toSongEntity() ?: mediaItem.toSongEntity(),
                        )
                    }
                    Logger.w(TAG, "getDataOfNowPlayingState: ${nowPlayingState.value}")
                }
                ensureCurrentMetadata()
                songEntityJob =
                    launch {
                        collectCurrentSongMetadata(
                            songs = songRepository.getSongAsFlow(videoId).cancellable().filterNotNull(),
                            isCurrent = ::isCurrentMetadata,
                            explicitContentAllowed = { dataStoreManager.explicitContentEnabled.first() != FALSE },
                            isExplicit = { it.isExplicit },
                            onBlocked = {
                                Toast.makeText(context, context.getString(R.string.explicit_content_blocked), Toast.LENGTH_LONG).show()
                                if (player.hasNextMediaItem()) {
                                    player.seekToNext()
                                } else if (player.hasPreviousMediaItem()) {
                                    player.seekToPrevious()
                                } else {
                                    player.stop()
                                }
                            },
                            publish = { songEntity ->
                                _nowPlayingState.update { it.copy(songEntity = songEntity) }
                                _controlState.update { it.copy(isLiked = songEntity.liked) }
                            },
                        )
                    }
            }
    }

    private suspend fun observeSponsorSegments() {
        runCurrentTrackSetting(
            listeningTrack,
            dataStoreManager.sponsorBlockEnabled.map { it == TRUE },
            com.maxrave.common.WatchOfflinePolicy.changes,
            clear = { segmentsTrack = null; _skipSegments.value = null },
            effect = { track -> streamRepository.getSkipSegments(track.videoId).cancellable().first() },
            publish = { track, response ->
                if (!released && track == listeningTrack.value) when (response) {
                    is Resource.Success -> { segmentsTrack = track; _skipSegments.value = response.data }
                    is Resource.Error -> { segmentsTrack = null; _skipSegments.value = null }
                }
            },
            onFailure = { Logger.e(TAG, "Couldn’t refresh SponsorBlock segments.") },
        )
    }

    private suspend fun observePlaybackReporting() {
        runCurrentTrackSetting(
            listeningTrack,
            dataStoreManager.sendBackToGoogle.map { it == TRUE },
            com.maxrave.common.WatchOfflinePolicy.changes,
            clear = { _format.value = null },
            effect = { track ->
                streamRepository.getFormatFlow(track.videoId).cancellable().collectLatest { value ->
                    currentCoroutineContext().ensureActive()
                    if (value != null && value.videoId == track.videoId && reportingAllowed(track)) {
                        _format.value = value
                        reportCurrentTrack(track, value)
                    } else _format.value = null
                }
            },
            publish = { _, _ -> },
            onFailure = { Logger.e(TAG, "Couldn’t report playback for this track.") },
        )
    }

    private suspend fun reportingAllowed(track: ListeningTrack): Boolean {
        currentCoroutineContext().ensureActive()
        return !released && listeningTrack.value == track && !com.maxrave.common.WatchOfflinePolicy.enabled &&
            dataStoreManager.sendBackToGoogle.first() == TRUE
    }

    private suspend fun reportCurrentTrack(track: ListeningTrack, format: NewFormatEntity) {
        val playback = format.playbackTrackingVideostatsPlaybackUrl ?: return
        val atr = format.playbackTrackingAtrUrl ?: return
        val watchTime = format.playbackTrackingVideostatsWatchtimeUrl ?: return
        val cpn = format.cpn ?: return
        val playlist = queueData.value.data.playlistId
        if (!reportingAllowed(track)) return
        streamRepository.initPlayback(playback, atr, watchTime, cpn, playlist).cancellable().collect { response ->
            if (response.first == 204 && reportingAllowed(track)) {
                // Enabling reporting mid-song starts from the current position instead of waiting for an old early-song milestone.
                val currentPosition = player.currentPosition
                val start = reportingStartMilestones(response.second, currentPosition).last()
                val schedule = WatchTimeSchedule((start * 1000).toLong(), reportingSeekGeneration, currentPosition)
                simpleMediaState.collect progress@ { state ->
                    if (state !is SimpleMediaState.Progress || !reportingAllowed(track)) return@progress
                    val span = schedule.update(state.progress, reportingSeekGeneration, player.duration) ?: return@progress
                    if (reportingAllowed(track)) streamRepository.updateWatchTime(watchTime, span.milestones(), cpn, playlist)
                        .cancellable().collect { }
                }
            }
        }
    }

    private fun updateNextPreviousTrackAvailability() {
        _controlState.value =
            _controlState.value.copy(
                isNextAvailable = player.hasNextMediaItem(),
                isPreviousAvailable = player.hasPreviousMediaItem(),
            )
    }

    private fun addMediaItemNotSet(
        mediaItem: GenericMediaItem,
        index: Int? = null,
    ) {
        index?.let {
            player.addMediaItem(it, mediaItem)
        } ?: player.addMediaItem(mediaItem)
        if (player.mediaItemCount == 1) {
            player.prepare()
            player.playWhenReady = true
        }
        updateNextPreviousTrackAvailability()
    }

    private fun moveMediaItem(
        fromIndex: Int,
        newIndex: Int,
    ) {
        player.moveMediaItem(fromIndex, newIndex)
        _currentSongIndex.value = player.currentMediaItemIndex
    }

    private fun skipSegment(position: Long) {
        if (position in 0..player.duration) {
            player.seekTo(position)
        } else if (position > player.duration) {
            player.seekToNext()
        }
    }

    private fun syncEqualizerSession(active: Boolean) {
        equalizerSession.update(player.audioSessionId, active).forEach { command ->
            context.sendBroadcast(
                Intent(if (command.open) AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION else AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, command.sessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                    putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                },
            )
        }
    }

    @SuppressLint("PrivateResource")
    private fun updateNotification() {
        updateNotificationJob?.cancel()
        updateNotificationJob =
            coroutineScope.launch {
                var id = (player.currentMediaItem?.mediaId ?: "")
                if (id.contains("Video")) {
                    id = id.removePrefix("Video")
                }
                val liked =
                    songRepository
                        .getSongById(id)
                        .singleOrNull()
                        ?.liked ?: false
                Logger.w("Check liked", liked.toString())
                _controlState.value = _controlState.value.copy(isLiked = liked)
                setNotificationLayout.invoke(
                    liked,
                    controlState.value.isShuffle,
                    controlState.value.repeatState,
                )
            }
    }

    // Region: Override functions
    override fun startProgressUpdate() {
        if (progressJob?.isActive == true) return
        progressJob =
            coroutineScope.launch {
                while (true) {
                    delay(if (boundedPlaybackWork) com.maxrave.common.WatchPlaybackWork.progressIntervalMs(
                        com.maxrave.common.WatchPlaybackWork.activityVisible,
                        context.getSystemService(android.os.PowerManager::class.java).isInteractive,
                        com.maxrave.common.WatchPlaybackWork.preciseTimingRequired) else 100L)
                    _simpleMediaState.value = SimpleMediaState.Progress(player.currentPosition)
                }
            }
    }

    override fun startBufferedUpdate() {
        if (bufferedJob?.isActive == true) return
        bufferedJob =
            coroutineScope.launch {
                while (true) {
                    delay(if (boundedPlaybackWork) com.maxrave.common.WatchPlaybackWork.progressIntervalMs(
                        com.maxrave.common.WatchPlaybackWork.activityVisible,
                        context.getSystemService(android.os.PowerManager::class.java).isInteractive, false) else 500L)
                    _simpleMediaState.value =
                        SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
                }
            }
    }

    override fun stopProgressUpdate() {
        progressJob?.cancel()
        Logger.w(TAG, "stopProgressUpdate: ${progressJob?.isActive}")
    }

    override fun stopBufferedUpdate() {
        bufferedJob?.cancel()
        _simpleMediaState.value =
            SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
    }

    override suspend fun onPlayerEvent(playerEvent: PlayerEvent) {
        when (playerEvent) {
            PlayerEvent.Backward -> player.seekBack()
            PlayerEvent.Forward -> player.seekForward()
            PlayerEvent.PlayPause -> {
                if (player.mediaItemCount == 0) return
                if (player.isPlaying) {
                    player.pause()
                    stopProgressUpdate()
                } else {
                    when (player.playbackState) {
                        PlayerConstants.STATE_IDLE -> player.prepare()
                        PlayerConstants.STATE_ENDED -> player.seekTo(0)
                    }
                    player.play()
                    startProgressUpdate()
                }
            }

            PlayerEvent.Next -> {
                resetCrossfade()
                player.seekToNext()
            }
            PlayerEvent.Previous -> {
                resetCrossfade()
                player.seekToPrevious()
            }
            PlayerEvent.Stop -> {
                _playbackFailure.value = null
                stopProgressUpdate()
                player.stop()
                _nowPlayingState.value = NowPlayingTrackState.initial()
            }

            is PlayerEvent.UpdateProgress -> player.seekTo((player.duration * playerEvent.newProgress / 100).toLong())
            PlayerEvent.Shuffle -> {
                if (player.shuffleModeEnabled) {
                    player.shuffleModeEnabled = false
                    _controlState.value = _controlState.value.copy(isShuffle = false)
                } else {
                    player.shuffleModeEnabled = true
                    _controlState.value = _controlState.value.copy(isShuffle = true)
                }
                updateNotification()
            }

            PlayerEvent.Repeat -> {
                when (player.repeatMode) {
                    PlayerConstants.REPEAT_MODE_OFF -> {
                        player.repeatMode = PlayerConstants.REPEAT_MODE_ALL
                        _controlState.value = _controlState.value.copy(repeatState = RepeatState.All)
                    }

                    PlayerConstants.REPEAT_MODE_ONE -> {
                        player.repeatMode = PlayerConstants.REPEAT_MODE_OFF
                        _controlState.value = _controlState.value.copy(repeatState = RepeatState.None)
                    }

                    PlayerConstants.REPEAT_MODE_ALL -> {
                        player.repeatMode = PlayerConstants.REPEAT_MODE_ONE
                        _controlState.value = _controlState.value.copy(repeatState = RepeatState.One)
                    }

                    else -> {
                        when (controlState.first().repeatState) {
                            RepeatState.None -> {
                                player.repeatMode = PlayerConstants.REPEAT_MODE_ALL
                                _controlState.value = _controlState.value.copy(repeatState = RepeatState.All)
                            }

                            RepeatState.One -> {
                                player.repeatMode = PlayerConstants.REPEAT_MODE_ALL
                                _controlState.value = _controlState.value.copy(repeatState = RepeatState.All)
                            }

                            RepeatState.All -> {
                                player.repeatMode = PlayerConstants.REPEAT_MODE_ONE
                                _controlState.value = _controlState.value.copy(repeatState = RepeatState.One)
                            }
                        }
                    }
                }
            }

            PlayerEvent.ToggleLike -> {
                toggleLike()
            }
        }
    }

    override fun toggleRadio() {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        coroutineScope.launch {
            val currentSong = nowPlayingState.value.songEntity ?: return@launch
            Logger.d(TAG, "toggleRadio: ${currentSong.title}")
            songRepository
                .getRadioFromEndpoint(
                    YouTubeWatchEndpoint(
                        videoId = currentSong.videoId,
                        playlistId = "RDAMVM${currentSong.videoId}",
                    ),
                ).collectLatest { res ->
                    val data = res.data
                    when (res) {
                        is Resource.Success if (data != null && data.first.isNotEmpty()) -> {
                            setQueueData(
                                QueueData.Data(
                                    listTracks = data.first,
                                    firstPlayedTrack = data.first.first(),
                                    playlistId = "RDAMVM${currentSong.videoId}",
                                    playlistName = "\"${currentSong.title}\" Radio",
                                    playlistType = PlaylistType.RADIO,
                                    continuation = data.second,
                                ),
                            )
                            clearMediaItems()
                            currentSong.durationSeconds.let {
                                songRepository.updateDurationSeconds(it, currentSong.videoId)
                            }
                            addMediaItem(currentSong.toGenericMediaItem(), playWhenReady = true)
                            loadPlaylistOrAlbum(0)
                        }
                        else -> {
                            Logger.e(TAG, "toggleRadio: ${res.message}")
                        }
                    }
                }
        }
    }

    override fun toggleLike() {
        Logger.w(TAG, "toggleLike: ${nowPlayingState.value.mediaItem.mediaId}")
        toggleLikeJob?.cancel()
        toggleLikeJob =
            coroutineScope.launch {
                var id = (player.currentMediaItem?.mediaId ?: "")
                if (id.contains("Video")) {
                    id = id.removePrefix("Video")
                }
                songRepository.updateLikeStatus(
                    id,
                    if (!(controlState.first().isLiked)) 1 else 0,
                )
                delay(200)
                updateNotification()
            }
    }

    override fun like(liked: Boolean) {
        _controlState.value = _controlState.value.copy(isLiked = liked)
        updateNotification()
    }

    override fun resetSongAndQueue() {
        _playbackFailure.value = null
        queueGeneration++
        cancelMetadataObservation()
        player.clearMediaItems()
        _queueData.value = QueueData()
    }

    override fun sleepStart(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerJob =
            coroutineScope.launch(Dispatchers.Main) {
                _sleepTimerState.update {
                    it.copy(isDone = false, timeRemaining = minutes)
                }
                var count = minutes
                while (count > 0) {
                    delay(60 * 1000L)
                    count--
                    _sleepTimerState.update {
                        it.copy(isDone = false, timeRemaining = count)
                    }
                }
                player.pause()
                _sleepTimerState.update {
                    it.copy(isDone = true, timeRemaining = 0)
                }
            }
    }

    override fun sleepStop() {
        sleepTimerJob?.cancel()
        _sleepTimerState.value = SleepTimerState(false, 0)
    }

    override fun removeMediaItem(position: Int) {
        player.removeMediaItem(position)
        val temp =
            _queueData.value.data.listTracks
                .toMutableList()
        temp.removeAt(position)
        _queueData.update {
            it.copy(
                data =
                    it.data.copy(
                        listTracks = temp,
                    ),
            )
        }
        _currentSongIndex.value = player.currentMediaItemIndex
    }

    override fun addMediaItem(
        mediaItem: GenericMediaItem,
        playWhenReady: Boolean,
    ) {
        _playbackFailure.value = null
        cancelMetadataObservation()
        // setMediaItem replaces the timeline atomically. An empty intermediate timeline
        // needlessly removes the media notification while its replacement is starting.
        player.setMediaItem(mediaItem)
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    override fun clearMediaItems() {
        _playbackFailure.value = null
        cancelMetadataObservation()
        player.clearMediaItems()
    }

    override suspend fun prepareTransferredQueue(queue: QueueData.Data, index: Int, positionMs: Long, shuffle: Boolean, repeat: Int,
        playbackOrder: List<Int>, preparePlayer: Boolean) {
        val initialGeneration = queueGeneration
        val initialIndex = player.currentMediaItemIndex
        val initialPosition = player.currentPosition
        val tracks = queue.listTracks
        require(tracks.isNotEmpty() && index in tracks.indices && positionMs >= 0 && repeat in 0..2) { "Invalid playback queue." }
        require(!shuffle || playbackOrder.size == tracks.size && playbackOrder.toSet() == tracks.indices.toSet()) { "Invalid shuffle order." }
        require(tracks.all { com.maxrave.common.CatalogItem.validId(com.maxrave.common.CatalogKind.SONG, it.videoId) && it.title.isNotBlank() }) {
            "A queue track has incomplete details."
        }
        if (com.maxrave.common.WatchOfflinePolicy.enabled) {
            require(tracks.all { it.videoId in com.maxrave.common.WatchOfflinePolicy.readyIds }) {
                "Some tracks are not downloaded on this watch. Turn off offline mode to transfer this queue."
            }
        }
        require(dataStoreManager.explicitContentEnabled.first() != FALSE || tracks.none { it.isExplicit }) {
            "Explicit recordings are disabled on the destination."
        }
        songRepository.insertSongs(tracks.distinctBy { it.videoId }.map { it.toSongEntity() })
        // ExoPlayer keeps playWhenReady=true after the final track ends. The transfer
        // snapshot already treats that terminal state as paused; use the same rule here.
        val destinationIdle = !player.playWhenReady || player.playbackState == PlayerConstants.STATE_ENDED
        check(queueGeneration == initialGeneration && destinationIdle && player.currentMediaItemIndex == initialIndex &&
            kotlin.math.abs(player.currentPosition - initialPosition) <= 1_000) { "Playback changed on the destination. Try again." }
        // Never call addMediaItemList here: its first-item helper intentionally auto-plays ordinary queues.
        loadJob?.cancel()
        player.pause()
        player.playWhenReady = false
        player.stop()
        clearMediaItems()
        setQueueData(queue.copy(firstPlayedTrack = tracks[index], continuation = null))
        player.shuffleModeEnabled = false
        tracks.forEach { track ->
            val item = track.toGenericMediaItem()
            player.addMediaItem(item.copy(metadata = item.metadata.copy(description = MERGING_DATA_TYPE.SONG)))
        }
        player.repeatMode = repeat
        if (shuffle) player.setPlaybackOrder(playbackOrder)
        player.shuffleModeEnabled = shuffle
        player.seekTo(index, positionMs)
        _currentSongIndex.value = index
        _queueData.update { it.copy(queueState = QueueData.StateSource.STATE_INITIALIZED) }
        if (preparePlayer) player.prepare()
        player.playWhenReady = false
        updateNextPreviousTrackAvailability()
    }

    override fun addMediaItemList(mediaItemList: List<GenericMediaItem>) {
        for (mediaItem in mediaItemList) {
            addMediaItemNotSet(mediaItem)
        }
    }

    override fun playMediaItemInMediaSource(index: Int) {
        player.seekTo(index, 0)
        player.prepare()
        player.playWhenReady = true
    }

    override fun currentSongIndex(): Int = player.currentMediaItemIndex

    override suspend fun swap(
        from: Int,
        to: Int,
    ) {
        if (from < to) {
            for (i in from until to) {
                moveItemDown(i)
            }
        } else {
            for (i in from downTo to + 1) {
                moveItemUp(i)
            }
        }
    }

    override fun resetCrossfade() {
        _controlState.update {
            it.copy(
                isCrossfading = false,
            )
        }
    }

    override fun shufflePlaylist(randomTrackIndex: Int) {
        val playlistId = _queueData.value.data.playlistId ?: return
        val firstPlayedTrack = _queueData.value.data.firstPlayedTrack ?: return
        coroutineScope.launch {
            if (playlistId.startsWith(LOCAL_PLAYLIST_ID)) {
                songRepository.insertSong(firstPlayedTrack.toSongEntity()).collect {
                    Logger.w(TAG, "Inserted song: ${firstPlayedTrack.title}")
                }
                clearMediaItems()
                firstPlayedTrack.durationSeconds?.let {
                    songRepository.updateDurationSeconds(it, firstPlayedTrack.videoId)
                }
                addMediaItem(firstPlayedTrack.toGenericMediaItem(), playWhenReady = true)
                val longId = playlistId.replace(LOCAL_PLAYLIST_ID, "").toLong()
                val localPlaylist = localPlaylistRepository.getLocalPlaylist(longId).lastOrNull()?.data
                if (localPlaylist != null) {
                    Logger.w(TAG, "shufflePlaylist: Local playlist track size ${localPlaylist.tracks?.size}")
                    val trackCount = localPlaylist.tracks?.size ?: return@launch
                    val listPosition =
                        (0 until trackCount).toMutableList().apply {
                            remove(randomTrackIndex)
                        }
                    if (listPosition.isEmpty()) return@launch
                    listPosition.shuffle()
                    _queueData.update {
                        it.copy(
                            // After shuffle prefix is offset and list position
                            data =
                                it.data.copy(
                                    continuation = "SHUFFLE0_${fromListIntToString(listPosition)}",
                                ),
                        )
                    }
                    loadMore()
                }
            }
        }
    }

    override fun loadMore() {
        if (com.maxrave.common.WatchOfflinePolicy.enabled || queueData.value.data.playlistId == "wear_downloads" || queueData.value.data.playlistId?.startsWith("wear_offline_") == true) return
        // A prepared offline queue is finite, even when the ordinary Endless queue setting is enabled.
        if (queueData.value.data.playlistId?.startsWith("wear_offline_") == true) return
        if (queueData.value.queueState == QueueData.StateSource.STATE_INITIALIZING) return
        val generation = queueGeneration
        // Separate local and remote data
        // Local Add Prefix to PlaylistID to differentiate between local and remote
        // Local: LC-PlaylistID
        val playlistId = _queueData.value.data.playlistId ?: return
        Logger.w("Check loadMore", playlistId.toString())
        val continuation = _queueData.value.data.continuation
        Logger.w("Check loadMore", continuation.toString())
        if (continuation != null) {
            if (playlistId.startsWith(LOCAL_PLAYLIST_ID)) {
                coroutineScope.launch {
                    _queueData.update {
                        it.copy(
                            queueState = QueueData.StateSource.STATE_INITIALIZING,
                        )
                    }
                    val longId =
                        try {
                            playlistId.replace(LOCAL_PLAYLIST_ID, "").toLong()
                        } catch (e: NumberFormatException) {
                            return@launch
                        }
                    Logger.w("Check loadMore", longId.toString())
                    if (continuation.startsWith("SHUFFLE")) {
                        val regex = Regex("(?<=SHUFFLE)\\d+(?=_)")
                        var offset = regex.find(continuation)?.value?.toInt() ?: return@launch
                        val posString = continuation.removePrefix("SHUFFLE${offset}_")
                        val listPosition = fromStringToListInt(posString) ?: return@launch
                        val theLastLoad = 50 * (offset + 1) >= listPosition.size
                        localPlaylistRepository
                            .getPlaylistPairSongByListPosition(
                                longId,
                                listPosition.subList(50 * offset, if (theLastLoad) listPosition.size else 50 * (offset + 1)),
                            ).singleOrNull()
                            ?.let { pair ->
                                Logger.w("Check loadMore response", pair.size.toString())
                                songRepository.getSongsByListVideoId(pair.map { it.songId }).lastOrNull()?.let { songs ->
                                    if (songs.isNotEmpty()) {
                                        delay(300)
                                        if (released || generation != queueGeneration) return@launch
                                        if (!loadMoreCatalog(songs.toArrayListTrack())) return@launch
                                        offset++
                                        _queueData.update {
                                            it.copy(
                                                data =
                                                    it.data.copy(
                                                        continuation =
                                                            if (!theLastLoad) {
                                                                "SHUFFLE${offset}_$posString"
                                                            } else {
                                                                null
                                                            },
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                    } else if (continuation.startsWith(ASC) || continuation.startsWith(DESC)) {
                        val filter = if (continuation.startsWith(ASC)) FilterState.OlderFirst else FilterState.NewerFirst
                        val offset =
                            if (filter == FilterState.OlderFirst) {
                                continuation
                                    .removePrefix(
                                        ASC,
                                    ).toInt()
                            } else {
                                continuation.removePrefix(DESC).toInt()
                            }
                        val total =
                            localPlaylistRepository
                                .getLocalPlaylist(longId)
                                .lastOrNull()
                                ?.data
                                ?.tracks
                                ?.size ?: 0
                        localPlaylistRepository
                            .getPlaylistPairSongByOffset(
                                longId,
                                offset,
                                filter,
                                total,
                            ).lastOrNull()
                            ?.let { pair ->
                                Logger.w("Check loadMore response", pair.size.toString())
                                songRepository.getSongsByListVideoId(pair.map { it.songId }).single().let { songs ->
                                    if (songs.isNotEmpty()) {
                                        delay(300)
                                        if (released || generation != queueGeneration) return@launch
                                        if (!loadMoreCatalog(songs.toArrayListTrack())) return@launch
                                        _queueData.update {
                                            it.copy(
                                                data =
                                                    it.data.copy(
                                                        continuation =
                                                            if (filter ==
                                                                FilterState.OlderFirst
                                                            ) {
                                                                ASC + (offset + 1)
                                                            } else {
                                                                DESC + (offset + 1).toString()
                                                            },
                                                    ),
                                            )
                                        }
                                    } else {
                                        _queueData.update {
                                            it.copy(
                                                queueState = QueueData.StateSource.STATE_INITIALIZED,
                                            )
                                        }
                                    }
                                }
                            }
                    }
                }
            } else {
                coroutineScope.launch {
                    _queueData.update {
                        it.copy(
                            queueState = QueueData.StateSource.STATE_INITIALIZING,
                        )
                    }
                    Logger.w(TAG, "Check loadMore continuation $continuation")
                    songRepository
                        .getContinueTrack(playlistId, continuation)
                        .lastOrNull()
                        .let { response ->
                            if (released || generation != queueGeneration) return@launch
                            val list = response?.first
                            if (list != null) {
                                Logger.w(TAG, "Check loadMore response $response")
                                if (!loadMoreCatalog(list)) return@launch
                                _queueData.update {
                                    it.copy(
                                        data =
                                            it.data.copy(
                                                continuation = response.second,
                                            ),
                                    )
                                }
                            } else {
                                _queueData.update {
                                    it.copy(
                                        data =
                                            it.data.copy(
                                                continuation = null,
                                            ),
                                    )
                                }
                                if (endlessQueueEnabled) {
                                    Logger.w(TAG, "loadMore: Endless Queue")
                                    val lastTrack =
                                        queueData.value.data.listTracks
                                            .lastOrNull() ?: return@launch
                                    val radioId = "RDAMVM${lastTrack.videoId}"
                                    if (radioId == queueData.value.data.playlistId) {
                                        Logger.w(TAG, "loadMore: Already in radio mode")
                                        return@launch
                                    }
                                    _queueData.update {
                                        it.copy(
                                            data =
                                                it.data.copy(
                                                    playlistId = radioId,
                                                    playlistType = PlaylistType.RADIO,
                                                ),
                                            queueState = QueueData.StateSource.STATE_INITIALIZED,
                                        )
                                    }
                                    Logger.d("Check loadMore", "queueData: ${queueData.value}")
                                    getRelated(lastTrack.videoId)
                                }
                            }
                        }
                }
            }
        } else if (endlessQueueEnabled) {
            Logger.w(TAG, "loadMore: Endless Queue")
            val lastTrack =
                queueData.value.data.listTracks
                    .lastOrNull() ?: return
            _queueData.update {
                it.copy(
                    queueState = QueueData.StateSource.STATE_INITIALIZED,
                    data = it.data.copy(playlistId = "RDAMVM${lastTrack.videoId}", playlistType = PlaylistType.RADIO),
                )
            }
            Logger.d("Check loadMore", "queueData: ${queueData.value}")
            getRelated(lastTrack.videoId)
        }
    }

    override fun getRelated(videoId: String) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        if (queueData.value.queueState == QueueData.StateSource.STATE_INITIALIZING) return
        val generation = queueGeneration
        _queueData.update { it.copy(queueState = QueueData.StateSource.STATE_INITIALIZING) }
        coroutineScope.launch {
            songRepository.getRelatedData(videoId).collect { response ->
                if (released || generation != queueGeneration) return@collect
                when (response) {
                    is Resource.Success -> {
                        if (!loadMoreCatalog(response.data?.first?.toCollection(arrayListOf()) ?: arrayListOf())) return@collect
                        _queueData.update {
                            it.copy(
                                data =
                                    it.data.copy(
                                        continuation = response.data?.second,
                                    ),
                            )
                        }
                    }
                    is Resource.Error -> {
                        Logger.d("Check Related", "getRelated: ${response.message}")
                        _queueData.update {
                            it.copy(
                                queueState = QueueData.StateSource.STATE_INITIALIZED,
                                data =
                                    it.data.copy(
                                        continuation = null,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun setQueueData(queueData: QueueData.Data) {
        queueGeneration++
        _queueData.update {
            it.copy(
                data = queueData,
                queueState = QueueData.StateSource.STATE_CREATED,
            )
        }
        Logger.w(TAG, "setQueueData: $queueData")
    }

    override fun getCurrentMediaItem(): GenericMediaItem? = player.currentMediaItem

    override suspend fun moveItemUp(position: Int) {
        moveMediaItem(position, position - 1)
        queueData.value.data.listTracks.toMutableList().let { list ->
            val temp = list[position]
            list[position] = list[position - 1]
            list[position - 1] = temp
            _queueData.update {
                it.copy(
                    data = it.data.copy(listTracks = list),
                )
            }
        }
        _currentSongIndex.value = player.currentMediaItemIndex
    }

    override suspend fun moveItemDown(position: Int) {
        moveMediaItem(position, position + 1)
        queueData.value.data.listTracks.toMutableList().let { list ->
            val temp = list[position]
            list[position] = list[position + 1]
            list[position + 1] = temp
            _queueData.update {
                it.copy(
                    data = it.data.copy(listTracks = list),
                )
            }
        }
        _currentSongIndex.value = player.currentMediaItemIndex
    }

    override fun addFirstMediaItemToIndex(
        mediaItem: GenericMediaItem?,
        index: Int,
    ) {
        if (mediaItem != null) {
            Logger.d("MusicSource", "addFirstMediaItem: ${mediaItem.mediaId}")
            moveMediaItem(0, index)
        }
    }

    override fun reset() {
        queueGeneration++
        _queueData.value = QueueData()
    }

    override suspend fun load(
        downloaded: Int,
        index: Int?,
    ) {
        if (updateCatalog(downloaded, index)) {
            if (index != 0 && index != null) {
                moveMediaItem(0, index)
            }
            updateNextPreviousTrackAvailability()
            _queueData.update {
                it.copy(
                    queueState = QueueData.StateSource.STATE_INITIALIZED,
                )
            }
        }
    }

    override suspend fun loadMoreCatalog(
        listTrack: ArrayList<Track>,
        isAddToQueue: Boolean,
    ): Boolean {
        if (com.maxrave.common.WatchOfflinePolicy.enabled && listTrack.any { it.videoId !in com.maxrave.common.WatchOfflinePolicy.readyIds }) return false
        val generation = queueGeneration
        if (isAddToQueue) {
            val endless = dataStoreManager.endlessQueue.first() == TRUE
            if (released || generation != queueGeneration) return false
            val reason = queueData.value.addToQueueBlock(endless)
            if (reason != null) {
                Toast.makeText(context, reason.message, Toast.LENGTH_LONG).show()
                return false
            }
        }
        Logger.d("Queue", listTrack.map { it.title }.toString())
        _queueData.update {
            it.copy(
                queueState = QueueData.StateSource.STATE_INITIALIZING,
            )
        }
        val catalogMetadata: ArrayList<Track> = arrayListOf()
        for (i in 0 until listTrack.size) {
            if (released || queueGeneration != generation) return false
            val track = listTrack[i]
            var thumbUrl =
                track.thumbnails?.lastOrNull()?.url
                    ?: "https://i.ytimg.com/vi/${track.videoId}/maxresdefault.jpg"
            if (thumbUrl.contains("w120")) {
                thumbUrl = Regex("([wh])120").replace(thumbUrl, "$1544")
            }
            val artistName: String = track.artists.toListName().connectArtists()
            val isSong =
                (
                    track.thumbnails?.lastOrNull()?.height != 0 &&
                        track.thumbnails?.lastOrNull()?.height == track.thumbnails?.lastOrNull()?.width &&
                        track.thumbnails?.lastOrNull()?.height != null
                ) &&
                    (
                        !thumbUrl
                            .contains("hq720") &&
                            !thumbUrl
                                .contains("maxresdefault") &&
                            !thumbUrl.contains("sddefault")
                    )
            if (track.artists.isNullOrEmpty() && !com.maxrave.common.WatchOfflinePolicy.enabled) {
                songRepository
                    .getSongInfo(track.videoId)
                    .lastOrNull()
                    .let { songInfo ->
                        if (released || queueGeneration != generation) return false
                        if (songInfo != null) {
                            catalogMetadata.add(
                                track.copy(
                                    artists =
                                        listOf(
                                            Artist(
                                                songInfo.authorId,
                                                songInfo.author ?: "",
                                            ),
                                        ),
                                ),
                            )
                            addMediaItemNotSet(
                                GenericMediaItem(
                                    mediaId = track.videoId,
                                    uri = track.videoId,
                                    metadata =
                                        GenericMediaMetadata(
                                            title = track.title,
                                            artist = songInfo.author ?: "",
                                            albumTitle = track.album?.name,
                                            artworkUri = thumbUrl,
                                            description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                        ),
                                    customCacheKey = track.videoId,
                                ),
                            )
                        } else {
                            val mediaItem =
                                GenericMediaItem(
                                    mediaId = track.videoId,
                                    uri = track.videoId,
                                    metadata =
                                        GenericMediaMetadata(
                                            title = track.title,
                                            artist = "Various Artists",
                                            albumTitle = track.album?.name,
                                            artworkUri = thumbUrl,
                                            description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                        ),
                                    customCacheKey = track.videoId,
                                )
                            addMediaItemNotSet(mediaItem)
                            catalogMetadata.add(
                                track.copy(
                                    artists = listOf(Artist("", "Various Artists")),
                                ),
                            )
                        }
                    }
            } else {
                addMediaItemNotSet(
                    GenericMediaItem(
                        mediaId = track.videoId,
                        uri = track.videoId,
                        metadata =
                            GenericMediaMetadata(
                                title = track.title,
                                artist = artistName,
                                albumTitle = track.album?.name,
                                artworkUri = thumbUrl,
                                description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                            ),
                        customCacheKey = track.videoId,
                    ),
                )
                catalogMetadata.add(track)
            }
            Logger.d(
                "MusicSource",
                "updateCatalog: ${track.title}, ${catalogMetadata.size}",
            )
            Logger.d("MusicSource", "updateCatalog: ${track.title}")
        }
        if (!player.isPlaying && isAddToQueue) {
            player.playWhenReady = false
        }
        _queueData.update {
            it
                .copy(
                    queueState = QueueData.StateSource.STATE_INITIALIZED,
                ).addTrackList(catalogMetadata)
        }
        trimRadioHistory()
        return true
    }

    private fun trimRadioHistory() {
        val queue = queueData.value
        if (trimmingRadio || player.shuffleModeEnabled || !RadioQueueTrim.appliesTo(queue.data.playlistType, queue.data.playlistId)) return
        val count = RadioQueueTrim.countToDropFromFront(player.currentMediaItemIndex, player.mediaItemCount)
        if (count == 0 || queue.data.listTracks.size != player.mediaItemCount) return
        val ids = (0 until count).map { player.getMediaItemAt(it)?.mediaId ?: return }
        val remaining = RadioQueueTrim.afterFrontRemoved(queue.data.listTracks, ids) { it.videoId } ?: return
        trimmingRadio = true
        try {
            // Publish the mirror before the synchronous player callbacks from the single batch removal.
            _queueData.value = queue.copy(data = queue.data.copy(listTracks = remaining))
            player.removeMediaItems(0, count)
            _currentSongIndex.value = player.currentMediaItemIndex
        } finally { trimmingRadio = false }
    }

    override suspend fun updateCatalog(
        downloaded: Int,
        index: Int?,
    ): Boolean {
        val generation = queueGeneration
        _queueData.update {
            it.copy(
                queueState = QueueData.StateSource.STATE_INITIALIZING,
            )
        }
        val tempQueue: ArrayList<Track> = arrayListOf()
        tempQueue.addAll(queueData.value.data.listTracks)
        val chunkedList = tempQueue.chunked(100)
        // Reset queue
        _queueData.update {
            it.copy(
                data =
                    it.data.copy(
                        listTracks = arrayListOf(),
                    ),
            )
        }
        val current = if (index != null) tempQueue.getOrNull(index) else null
        chunkedList.forEachIndexed { chunkIndex, list ->
            val catalogMetadata: ArrayList<Track> = arrayListOf()
            Logger.w("SimpleMediaServiceHandler", "Catalog size: ${tempQueue.size}")
            Logger.w("SimpleMediaServiceHandler", "Skip index: $index")
            for (i in list.indices) {
                if (released || generation != queueGeneration) return false
                val track = list[i]
                // Skip only the selected occurrence; equal tracks elsewhere still belong in the queue.
                if (index != null && chunkIndex * 100 + i == index) continue
                var thumbUrl =
                    track.thumbnails?.lastOrNull()?.url
                        ?: "https://i.ytimg.com/vi/${track.videoId}/maxresdefault.jpg"
                if (thumbUrl.contains("w120")) {
                    thumbUrl = Regex("([wh])120").replace(thumbUrl, "$1544")
                }
                val isSong =
                    (
                        track.thumbnails?.lastOrNull()?.height != 0 &&
                            track.thumbnails?.lastOrNull()?.height == track.thumbnails?.lastOrNull()?.width &&
                            track.thumbnails?.lastOrNull()?.height != null
                    ) &&
                        (
                            !thumbUrl
                                .contains("hq720") &&
                                !thumbUrl
                                    .contains("maxresdefault") &&
                                !thumbUrl.contains("sddefault")
                        )
                if (downloaded == 1) {
                    if (track.artists.isNullOrEmpty() && !com.maxrave.common.WatchOfflinePolicy.enabled) {
                        songRepository.getSongInfo(track.videoId).lastOrNull().let { songInfo ->
                            if (released || generation != queueGeneration) return false
                            if (songInfo != null) {
                                val mediaItem =
                                    GenericMediaItem(
                                        mediaId = track.videoId,
                                        uri = track.videoId,
                                        metadata =
                                            GenericMediaMetadata(
                                                title = track.title,
                                                artist = songInfo.author ?: "",
                                                albumTitle = track.album?.name,
                                                artworkUri = thumbUrl,
                                                description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                            ),
                                        customCacheKey = track.videoId,
                                    )
                                addMediaItemNotSet(mediaItem)
                                catalogMetadata.add(
                                    track.copy(
                                        artists =
                                            listOf(
                                                Artist(
                                                    songInfo.authorId,
                                                    songInfo.author ?: "",
                                                ),
                                            ),
                                    ),
                                )
                            } else {
                                val mediaItem =
                                    GenericMediaItem(
                                        mediaId = track.videoId,
                                        uri = track.videoId,
                                        metadata =
                                            GenericMediaMetadata(
                                                title = track.title,
                                                artist = "Various Artists",
                                                albumTitle = track.album?.name,
                                                artworkUri = thumbUrl,
                                                description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                            ),
                                        customCacheKey = track.videoId,
                                    )
                                addMediaItemNotSet(mediaItem)
                                catalogMetadata.add(
                                    track.copy(
                                        artists = listOf(Artist("", "Various Artists")),
                                    ),
                                )
                            }
                        }
                    } else {
                        val mediaItem =
                            GenericMediaItem(
                                mediaId = track.videoId,
                                uri = track.videoId,
                                metadata =
                                    GenericMediaMetadata(
                                        title = track.title,
                                        artist = track.artists.toListName().connectArtists(),
                                        albumTitle = track.album?.name,
                                        artworkUri = thumbUrl,
                                        description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                    ),
                                customCacheKey = track.videoId,
                            )
                        addMediaItemNotSet(mediaItem)
                        catalogMetadata.add(track)
                    }
                    Logger.d("MusicSource", "updateCatalog: ${track.title}, ${catalogMetadata.size}")
                } else {
                    val artistName: String = track.artists.toListName().connectArtists()
                    if (track.artists.isNullOrEmpty() && !com.maxrave.common.WatchOfflinePolicy.enabled) {
                        songRepository
                            .getSongInfo(track.videoId)
                            .cancellable()
                            .lastOrNull()
                            .let { songInfo ->
                                if (released || generation != queueGeneration) return false
                                if (songInfo != null) {
                                    catalogMetadata.add(
                                        track.copy(
                                            artists =
                                                listOf(
                                                    Artist(
                                                        songInfo.authorId,
                                                        songInfo.author ?: "",
                                                    ),
                                                ),
                                        ),
                                    )
                                    addMediaItemNotSet(
                                        GenericMediaItem(
                                            mediaId = track.videoId,
                                            uri = track.videoId,
                                            metadata =
                                                GenericMediaMetadata(
                                                    title = track.title,
                                                    artist = songInfo.author ?: "",
                                                    albumTitle = track.album?.name,
                                                    artworkUri = thumbUrl,
                                                    description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                                ),
                                            customCacheKey = track.videoId,
                                        ),
                                    )
                                } else {
                                    val mediaItem =
                                        GenericMediaItem(
                                            mediaId = track.videoId,
                                            uri = track.videoId,
                                            metadata =
                                                GenericMediaMetadata(
                                                    title = track.title,
                                                    artist = "Various Artists",
                                                    albumTitle = track.album?.name,
                                                    artworkUri = thumbUrl,
                                                    description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                                ),
                                            customCacheKey = track.videoId,
                                        )
                                    addMediaItemNotSet(mediaItem)
                                    catalogMetadata.add(
                                        track.copy(
                                            artists = listOf(Artist("", "Various Artists")),
                                        ),
                                    )
                                }
                            }
                    } else {
                        addMediaItemNotSet(
                            GenericMediaItem(
                                mediaId = track.videoId,
                                uri = track.videoId,
                                metadata =
                                    GenericMediaMetadata(
                                        title = track.title,
                                        artist = artistName,
                                        albumTitle = track.album?.name,
                                        artworkUri = thumbUrl,
                                        description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                    ),
                                customCacheKey = track.videoId,
                            ),
                        )
                        catalogMetadata.add(track)
                    }
                    Logger.d(
                        "MusicSource",
                        "updateCatalog: ${track.title}, ${catalogMetadata.size}",
                    )
                    Logger.d("MusicSource", "updateCatalog: ${track.title}")
                }
            }
            _queueData.update {
                it.addTrackList(catalogMetadata)
            }
            delay(200)
        }
        if (released || generation != queueGeneration) return false
        if (current != null && index != null) {
            _queueData.update {
                it.addToIndex(current, index)
            }
        }
        Logger.w("SimpleMediaServiceHandler", "current queue: ${player.mediaItemCount}")
        return true
    }

    override fun addQueueToPlayer() {
        loadJob?.cancel()
        loadJob =
            coroutineScope.launch {
                load()
            }
    }

    override fun loadPlaylistOrAlbum(index: Int?) {
        loadJob?.cancel()
        loadJob =
            coroutineScope.launch {
                load(index = index)
            }
    }

    override fun setCurrentSongIndex(index: Int) {
        _currentSongIndex.value = index
    }

    override suspend fun playNext(track: Track) {
        val generation = queueGeneration
        _queueData.update {
            it.copy(
                queueState = QueueData.StateSource.STATE_INITIALIZING,
            )
        }
        val catalogMetadata: ArrayList<Track> =
            queueData.value.data.listTracks
                .toCollection(arrayListOf())
        var thumbUrl =
            track.thumbnails?.lastOrNull()?.url
                ?: "https://i.ytimg.com/vi/${track.videoId}/maxresdefault.jpg"
        if (thumbUrl.contains("w120")) {
            thumbUrl = Regex("([wh])120").replace(thumbUrl, "$1544")
        }
        val artistName: String = track.artists.toListName().connectArtists()
        val isSong =
            (
                track.thumbnails?.lastOrNull()?.height != 0 &&
                    track.thumbnails?.lastOrNull()?.height == track.thumbnails?.lastOrNull()?.width &&
                    track.thumbnails?.lastOrNull()?.height != null
            ) &&
                (
                    !thumbUrl
                        .contains("hq720") &&
                        !thumbUrl
                            .contains("maxresdefault") &&
                        !thumbUrl.contains("sddefault")
                )
        if ((player.currentMediaItemIndex + 1 in 0..queueData.value.data.listTracks.size)) {
            if (track.artists.isNullOrEmpty() && !com.maxrave.common.WatchOfflinePolicy.enabled) {
                songRepository.getSongInfo(track.videoId).cancellable().lastOrNull().let { songInfo ->
                    if (released || generation != queueGeneration) return
                    if (songInfo != null) {
                        catalogMetadata.add(
                            player.currentMediaItemIndex + 1,
                            track.copy(
                                artists =
                                    listOf(
                                        Artist(
                                            songInfo.authorId,
                                            songInfo.author ?: "",
                                        ),
                                    ),
                            ),
                        )
                        addMediaItemNotSet(
                            GenericMediaItem(
                                mediaId = track.videoId,
                                uri = track.videoId,
                                metadata =
                                    GenericMediaMetadata(
                                        title = track.title,
                                        artist = songInfo.author ?: "",
                                        albumTitle = track.album?.name,
                                        artworkUri = thumbUrl,
                                        description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                    ),
                                customCacheKey = track.videoId,
                            ),
                            player.currentMediaItemIndex + 1,
                        )
                    } else {
                        val mediaItem =
                            GenericMediaItem(
                                mediaId = track.videoId,
                                uri = track.videoId,
                                metadata =
                                    GenericMediaMetadata(
                                        title = track.title,
                                        artist = "Various Artists",
                                        albumTitle = track.album?.name,
                                        artworkUri = thumbUrl,
                                        description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                                    ),
                                customCacheKey = track.videoId,
                            )
                        addMediaItemNotSet(mediaItem, player.currentMediaItemIndex + 1)
                        catalogMetadata.add(
                            player.currentMediaItemIndex + 1,
                            track.copy(
                                artists = listOf(Artist("", "Various Artists")),
                            ),
                        )
                    }
                }
            } else {
                addMediaItemNotSet(
                    GenericMediaItem(
                        mediaId = track.videoId,
                        uri = track.videoId,
                        metadata =
                            GenericMediaMetadata(
                                title = track.title,
                                artist = artistName,
                                albumTitle = track.album?.name,
                                artworkUri = thumbUrl,
                                description = if (isSong) MERGING_DATA_TYPE.SONG else MERGING_DATA_TYPE.VIDEO,
                            ),
                        customCacheKey = track.videoId,
                    ),
                    player.currentMediaItemIndex + 1,
                )
                catalogMetadata.add(player.currentMediaItemIndex + 1, track)
            }
            Logger.d(
                "MusicSource",
                "updateCatalog: ${track.title}, ${catalogMetadata.size}",
            )
            Logger.d("MusicSource", "updateCatalog: ${track.title}")
            _queueData.update {
                it
                    .copy(
                        queueState = QueueData.StateSource.STATE_INITIALIZED,
                        data = it.data.copy(listTracks = catalogMetadata),
                    )
            }
        }
    }

    override suspend fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int?,
    ) {
        val track =
            when (anyTrack) {
                is Track -> anyTrack
                is SongEntity -> anyTrack.toTrack()
                else -> return
            }
        if (com.maxrave.common.WatchOfflinePolicy.enabled && track.videoId !in com.maxrave.common.WatchOfflinePolicy.readyIds) {
            Toast.makeText(context, "This track is not downloaded. Turn off offline mode to stream it.", Toast.LENGTH_SHORT).show()
            return
        }
        val generation = ++queueGeneration
        if (track.isExplicit && dataStoreManager.explicitContentEnabled.first() == FALSE) {
            Toast.makeText(context, context.getString(R.string.explicit_content_blocked), Toast.LENGTH_SHORT).show()
            return
        }
        songRepository.insertSong(track.toSongEntity()).singleOrNull()?.let {
            Logger.d(TAG, "Inserted song: ${track.title}")
        }
        if (released || queueGeneration != generation) return
        track.durationSeconds?.let {
            songRepository.updateDurationSeconds(it, track.videoId)
        }
        if (released || queueGeneration != generation) return
        if (type == SONG_CLICK || type == VIDEO_CLICK || type == SHARE) {
            setQueueData(QueueData.Data(
                listTracks = listOf(track), firstPlayedTrack = track,
                playlistId = "RDAMVM${track.videoId}", playlistName = track.title,
                playlistType = PlaylistType.RADIO, continuation = null,
            ))
        }
        addMediaItem(track.toGenericMediaItem(), playWhenReady = type != RECOVER_TRACK_QUEUE)
        when (type) {
            SONG_CLICK, VIDEO_CLICK, SHARE -> {
                getRelated(track.videoId)
            }
            PLAYLIST_CLICK, ALBUM_CLICK, RADIO_CLICK -> {
                loadPlaylistOrAlbum(index)
            }
        }
    }

    override suspend fun retryCurrentStream() {
        val currentMediaId = player.currentMediaItem?.mediaId.orEmpty()
        if (currentMediaId.isBlank()) return
        _playbackFailure.value = null

        val candidateIds =
            buildList {
                add(currentMediaId)
                if (!currentMediaId.startsWith(MERGING_DATA_TYPE.VIDEO)) {
                    add("${MERGING_DATA_TYPE.VIDEO}$currentMediaId")
                } else {
                    add(currentMediaId.removePrefix(MERGING_DATA_TYPE.VIDEO))
                }
            }.distinct()

        // Force resolver to fetch a fresh signed URL on next load.
        candidateIds.forEach { id ->
            streamRepository.getNewFormat(id).lastOrNull()?.let { old ->
                runCatching {
                    streamRepository.insertNewFormat(
                        old.copy(expiredTime = LocalDateTime.now().minusSeconds(10)),
                    )
                }.onFailure {
                    Logger.w(TAG, "retryCurrentStream: failed to expire format for $id: ${it.message}")
                }
            }
        }

        holdResolvingUi(if (isWatchDevice) 4500L else 2200L)
        _simpleMediaState.value = SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
        player.prepare()
        player.play()
        startProgressUpdate()
    }

    override fun getPlayerDuration(): Long = player.duration

    override fun getProgress(): Long = player.currentPosition

    override fun mayBeSaveRecentSong(runBlocking: Boolean) {
        val mediaId = player.currentMediaItem?.mediaId.orEmpty()
        val position = player.contentPosition
        val snapshot = queueData.value.data
        if (mediaId.isBlank() || snapshot.listTracks.isEmpty()) return
        val unit =
            suspend {
                saveQueueMutex.withLock {
                if (dataStoreManager.saveRecentSongAndQueue.first() == TRUE) {
                    dataStoreManager.saveRecentSong(
                        mediaId,
                        position,
                    )
                    dataStoreManager.setPlaylistFromSaved(snapshot.playlistName ?: "")
                    val temp: ArrayList<Track> = ArrayList()
                    temp.clear()
                    temp.addAll(snapshot.listTracks)
                    Logger.w("Check recover queue", temp.toString())
                    songRepository.recoverQueue(temp)
                }
                }
            }
        if (runBlocking) {
            runBlocking(Dispatchers.IO) { unit() }
        } else {
            coroutineScope.launch(Dispatchers.IO) { unit() }
        }
    }

    override fun mayBeNormalizeVolume() {
        if (loudnessSessionId != player.audioSessionId) {
            runCatching { loudnessEnhancer?.enabled = false }
            runCatching { loudnessEnhancer?.release() }
            loudnessEnhancer = null
            loudnessSessionId = player.audioSessionId
        }
        if (!normalizeVolume) {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            volumeNormalizationJob?.cancel()
            player.volume = if (isWatchDevice) com.maxrave.common.WatchPlaybackGain.value else 1f
            return
        }

        if (loudnessEnhancer == null && player.audioSessionId != PlayerConstants.AUDIO_SESSION_ID_UNSET) {
            try {
                loudnessEnhancer = LoudnessEnhancer(player.audioSessionId)
            } catch (e: Exception) {
                Logger.e(TAG, "mayBeNormalizeVolume: ${e.message}")
                e.printStackTrace()
            }
        }

        player.currentMediaItem?.mediaId?.let { songId ->
            val videoId =
                if (songId.contains("Video")) {
                    songId.removePrefix("Video")
                } else {
                    songId
                }
            volumeNormalizationJob?.cancel()
            volumeNormalizationJob =
                coroutineScope.launch(Dispatchers.Main) {
                    fun Float?.toMb() = ((this ?: 0f) * 100).toInt()
                    streamRepository
                        .getFormatFlow(videoId)
                        .cancellable()
                        .distinctUntilChanged()
                        .collectLatest { format ->
                            if (format != null) {
                                val loudnessMb =
                                    format.loudnessDb.toMb().let {
                                        if (it !in -2000..2000) {
                                            0
                                        } else {
                                            it
                                        }
                                    }
                                Logger.d(TAG, "Loudness: ${format.loudnessDb} db, $loudnessMb")
                                try {
                                    loudnessEnhancer?.setTargetGain(0f.toMb() - loudnessMb)
                                    loudnessEnhancer?.enabled = true
                                    Logger.w(
                                        TAG,
                                        "mayBeNormalizeVolume: ${loudnessEnhancer?.targetGain}",
                                    )
                                } catch (e: Exception) {
                                    Logger.e(TAG, "mayBeNormalizeVolume: ${e.message}")
                                    e.printStackTrace()
                                }
                                try {
                                    secondLoudnessEnhancer?.setTargetGain(0f.toMb() - loudnessMb)
                                    secondLoudnessEnhancer?.enabled = true
                                    Logger.w(
                                        TAG,
                                        "mayBeNormalizeVolume: ${secondLoudnessEnhancer?.targetGain}",
                                    )
                                } catch (e: Exception) {
                                    Logger.e(TAG, "mayBeNormalizeVolume: ${e.message}")
                                    e.printStackTrace()
                                }
                            }
                        }
                }
        }
    }

    override fun mayBeSavePlaybackState() {
        if (!savePlaybackEnabled || released) return
        val shuffle = player.shuffleModeEnabled
        val repeat = player.repeatMode
        coroutineScope.launch { dataStoreManager.recoverShuffleAndRepeatKey(shuffle, repeat) }
    }

    override fun mayBeRestoreQueue() {
        val generation = queueGeneration
        coroutineScope.launch {
            if (dataStoreManager.saveRecentSongAndQueue.first() == TRUE) {
                val currentPlayingTrack = songRepository.getSongById(dataStoreManager.recentMediaId.first()).lastOrNull()?.toTrack()
                if (currentPlayingTrack != null) {
                    val queue = songRepository.getSavedQueue().singleOrNull()
                    val position = dataStoreManager.recentPosition.first().toLong().coerceAtLeast(0)
                    val playlistName = dataStoreManager.playlistFromSaved.first()
                    if (released || queueGeneration != generation || player.mediaItemCount != 0) return@launch
                    setQueueData(
                        QueueData.Data(
                            listTracks = queue?.firstOrNull()?.listTrack?.toCollection(arrayListOf()) ?: arrayListOf(currentPlayingTrack),
                            firstPlayedTrack = currentPlayingTrack,
                            playlistId = LOCAL_PLAYLIST_ID_SAVED_QUEUE,
                            playlistName = playlistName,
                            playlistType = PlaylistType.PLAYLIST,
                            continuation = null,
                        ),
                    )
                    var index =
                        queue?.firstOrNull()?.listTrack?.map { it.videoId }?.indexOf(
                            currentPlayingTrack.videoId,
                        )
                    if (index == null || index == -1) index = 0
                    addMediaItem(currentPlayingTrack.toGenericMediaItem(), playWhenReady = false)
                    player.seekTo(position)
                    loadPlaylistOrAlbum(index = index)
                }
            }
        }
    }

    override fun shouldReleaseOnTaskRemoved() = killServiceOnExit

    override fun release() {
        if (released) return
        released = true
        listeningTrack.value = null
        settingsJob.cancel()
        if (boundedPlaybackWork) com.maxrave.common.WatchPlaybackWork.preciseTimingRequired = false
        val shuffle = player.shuffleModeEnabled
        val repeat = player.repeatMode
        queueGeneration++
        Logger.w("ServiceHandler", "Starting release process")
        try {
            // Save state first
            mayBeSaveRecentSong(true)
            if (savePlaybackEnabled) {
                runBlocking(Dispatchers.IO) { dataStoreManager.recoverShuffleAndRepeatKey(shuffle, repeat) }
            }

            // Stop and release player
            player.removeListener(this)

            // Release audio effects
            try {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null

                secondLoudnessEnhancer?.enabled = false
                secondLoudnessEnhancer?.release()
                secondLoudnessEnhancer = null
            } catch (e: Exception) {
                Logger.e("ServiceHandler", "Error releasing audio effects ${e.message}")
            }

            // Send close equalizer intent
            syncEqualizerSession(false)

            // Cancel all jobs
            progressJob?.cancel()
            progressJob = null
            bufferedJob?.cancel()
            bufferedJob = null
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            volumeNormalizationJob?.cancel()
            volumeNormalizationJob = null
            toggleLikeJob?.cancel()
            toggleLikeJob = null
            updateNotificationJob?.cancel()
            updateNotificationJob = null
            loadJob?.cancel()
            loadJob = null
            songEntityJob?.cancel()
            songEntityJob = null
            getSkipSegmentsJob?.cancel()
            getSkipSegmentsJob = null
            jobWatchtime?.cancel()
            jobWatchtime = null
            getDataOfNowPlayingTrackStateJob?.cancel()
            getDataOfNowPlayingTrackStateJob = null

            // IMPORTANT:
            // `coroutineScope` is injected as a shared singleton (SERVICE_SCOPE) used across the app/service.
            // Cancelling it here permanently breaks future launches (e.g. stream resolution) with
            // `JobCancellationException: Parent job is Completed`.
            // We cancel our own jobs above; do not cancel the shared scope.

            Logger.w("ServiceHandler", "Handler released successfully. Scope active: ${coroutineScope.isActive}")
        } catch (e: Exception) {
            Logger.e("ServiceHandler", "Error during release ${e.message}")
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val loaded =
            player.bufferedPosition.let {
                if (it > 0) {
                    it
                } else {
                    0
                }
            }
        val current =
            player.currentPosition.let {
                if (it > 0) {
                    it
                } else {
                    0
                }
            }
        when (playbackState) {
            PlayerConstants.STATE_IDLE -> {
                _simpleMediaState.value =
                    if (isResolvingUiHeld()) {
                        SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
                    } else {
                        SimpleMediaState.Initial
                    }
                Logger.d(TAG, "onPlaybackStateChanged: Idle")
            }
            PlayerConstants.STATE_ENDED -> {
                _simpleMediaState.value = SimpleMediaState.Ended
                Logger.d(TAG, "onPlaybackStateChanged: Ended")
            }
            PlayerConstants.STATE_READY -> {
                _playbackFailure.value = null
                Logger.d(TAG, "onPlaybackStateChanged: Ready")
                val currentMediaId = player.currentMediaItem?.mediaId
                if (!currentMediaId.isNullOrBlank() && currentMediaId == autoRetryMediaId) {
                    autoRetryCount = 0
                }
                resolvingUiHoldUntilMs = 0L
                _simpleMediaState.value = SimpleMediaState.Ready(player.duration)
            }
            else -> {
                if (playbackState == PlayerConstants.STATE_BUFFERING) _playbackFailure.value = null
                if (current >= loaded) {
                    _simpleMediaState.value = SimpleMediaState.Buffering(player.currentPosition)
                    Logger.d(TAG, "onPlaybackStateChanged: Buffering")
                }
            }
        }
    }

    override fun onSeeked(positionMs: Long) {
        reportingSeekGeneration++
        // Paused players have no progress ticker: publish the new position immediately.
        if (!player.isPlaying) _simpleMediaState.value = SimpleMediaState.Progress(positionMs)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        _controlState.value = _controlState.value.copy(isPlaying = isPlaying)
        updatePlayStatusForWidget(
            context,
            isPlaying,
        )
        if (isPlaying) {
            startProgressUpdate()
        } else {
            stopProgressUpdate()
            mayBeSaveRecentSong()
            mayBeSavePlaybackState()
        }
        updateNextPreviousTrackAvailability()
    }

    override fun onMediaItemTransition(
        mediaItem: GenericMediaItem?,
        reason: Int,
    ) {
        _playbackFailure.value = null
        if (mediaItem == null) cancelMetadataObservation()
        Logger.w(TAG, "Smooth Switching Transition Current Position: ${player.currentPosition}")
        mayBeNormalizeVolume()
        Logger.w(TAG, "REASON onMediaItemTransition: $reason")
        Logger.d(TAG, "Media Item Transition Media Item: ${mediaItem?.metadata?.title}")
        val transitionedId = mediaItem?.mediaId
        // A repeated song is still a new reporting/skipping occurrence even when its ID is unchanged.
        listeningOccurrence++
        listeningTrack.value = transitionedId?.takeIf { it.isNotBlank() }
            ?.let { ListeningTrack(it.removePrefix(MERGING_DATA_TYPE.VIDEO), listeningOccurrence) }
        if (!transitionedId.isNullOrBlank() && transitionedId != autoRetryMediaId) {
            autoRetryMediaId = transitionedId
            autoRetryCount = 0
            autoRetryJob?.cancel()
            autoRetryJob = null
        }
        if (mediaItem?.mediaId != _nowPlaying.value?.mediaId) {
            _nowPlaying.value = mediaItem
        }
        if (mediaItem?.mediaId != nowPlayingState.value.mediaItem.mediaId ||
            (mediaItem != null && getDataOfNowPlayingTrackStateJob?.isActive != true)) {
            Logger.w(TAG, "onMediaItemTransition: ${mediaItem?.mediaId}")
            if (mediaItem != null) {
                getDataOfNowPlayingState(mediaItem)
            } else {
                updateWidget(null)
                _nowPlayingState.update {
                    NowPlayingTrackState
                        .initial()
                }
            }
        }
        queueData.value.data.listTracks.let { list ->
            if (queueData.value.data.playlistId?.startsWith("wear_offline_") != true && (list.size > 3 || endlessQueueEnabled) &&
                list.size - player.currentMediaItemIndex < 3 &&
                list.size - player.currentMediaItemIndex >= 0 &&
                queueData.value.queueState == QueueData.StateSource.STATE_INITIALIZED
            ) {
                Logger.d("Check loadMore", "loadMore")
                loadMore()
            }
        }
        updateNextPreviousTrackAvailability()
        updateNotification()
        if (player.currentMediaItemIndex == 0) {
            resetCrossfade()
        }
    }

    override fun onTracksChanged(tracks: GenericTracks) {
        Logger.d(TAG, "onTracksChanged: ${tracks.groups.size}")
    }

    override fun onPlayerError(error: PlayerError) {
        val streamFailedWithHttpStatus =
            error.errorCodeName.contains("BAD_HTTP_STATUS", ignoreCase = true) ||
                (error.message?.contains("Response code: 403", ignoreCase = true) == true)
        val currentMediaId = player.currentMediaItem?.mediaId.orEmpty()
        // An access/lookup failure did not reject a media URL. Do not poison the previous track's format.
        if (currentMediaId.isNotBlank() && error.streamFailure == null) {
            val activeFormat = format.value
            val failedUrl = if (currentMediaId.startsWith(MERGING_DATA_TYPE.VIDEO)) activeFormat?.videoUrl else activeFormat?.audioUrl
            StreamHealthRegistry.markUrlFailure(failedUrl)
            if (streamFailedWithHttpStatus) {
                StreamHealthRegistry.markMediaItagFailure(currentMediaId, activeFormat?.itag)
                StreamHealthRegistry.markClientFailureFromUrl(currentMediaId, failedUrl)
            }
            StreamHealthRegistry.markMediaFailure(currentMediaId)
        }
        val shouldAutoRetry = error.streamFailure == null &&
            (streamFailedWithHttpStatus || error.errorCode == PlayerConstants.ERROR_CODE_TIMEOUT)
        if (shouldAutoRetry && scheduleAutoRetry(error)) return

        autoRetryJob?.cancel()
        autoRetryJob = null
        resolvingUiHoldUntilMs = 0L
        player.pause()
        stopProgressUpdate()
        stopBufferedUpdate()
        _simpleMediaState.value = SimpleMediaState.Initial
        val reason = error.streamFailure ?: StreamFailureReason.RESOLUTION_FAILED
        _playbackFailure.value = currentMediaId.takeIf { it.isNotBlank() }?.let { PlaybackFailure(it, reason) }
        Logger.e("Player Error", "Playback stopped: code=${error.errorCodeName} reason=${reason.name}")
        pushPlayerError(error)
        if (!isWatchDevice && isAppInForeground()) {
            Toast.makeText(context, reason.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun scheduleAutoRetry(error: PlayerError): Boolean {
        val currentMediaId = player.currentMediaItem?.mediaId.orEmpty()
        if (currentMediaId.isBlank()) return false

        if (autoRetryMediaId != currentMediaId) {
            autoRetryMediaId = currentMediaId
            autoRetryCount = 0
        }

        if (autoRetryCount >= maxAutoStreamRetries) {
            Logger.w(
                TAG,
                "Auto retry limit reached for mediaId=$currentMediaId after $autoRetryCount attempts",
            )
            return false
        }

        if (autoRetryJob?.isActive == true) {
            Logger.w(TAG, "Auto retry already scheduled for mediaId=$currentMediaId")
            return true
        }

        autoRetryCount += 1
        val attempt = autoRetryCount
        holdResolvingUi(if (isWatchDevice) 5000L else 2500L)
        Logger.w(
            TAG,
            "Auto retrying stream for mediaId=$currentMediaId attempt=$attempt/$maxAutoStreamRetries code=${error.errorCodeName}",
        )
        if (isAppInForeground()) {
            Toast
                .makeText(
                    context,
                    "Stream failed, retrying ($attempt/$maxAutoStreamRetries)â€¦",
                    Toast.LENGTH_SHORT,
                ).show()
        }

        autoRetryJob =
            coroutineScope.launch(Dispatchers.Main) {
                delay(if (isWatchDevice) 250L else 120L)
                runCatching { retryCurrentStream() }
                    .onFailure {
                        Logger.e(TAG, "Auto retry failed: ${it.message}")
                    }.also {
                        autoRetryJob = null
                    }
            }
        return true
    }

    override fun shouldOpenOrCloseEqualizerIntent(shouldOpen: Boolean) {
        syncEqualizerSession(shouldOpen)
        if (normalizeVolume && (loudnessSessionId != player.audioSessionId || (shouldOpen && loudnessEnhancer == null))) mayBeNormalizeVolume()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        when (shuffleModeEnabled) {
            true -> {
                _controlState.value = _controlState.value.copy(isShuffle = true)
            }

            false -> {
                _controlState.value = _controlState.value.copy(isShuffle = false)
            }
        }
        updateNextPreviousTrackAvailability()
        updateNotification()
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        updateNextPreviousTrackAvailability()
        when (repeatMode) {
            PlayerConstants.REPEAT_MODE_OFF ->
                _controlState.value =
                    _controlState.value.copy(repeatState = RepeatState.None)
            PlayerConstants.REPEAT_MODE_ONE ->
                _controlState.value =
                    _controlState.value.copy(repeatState = RepeatState.One)
            PlayerConstants.REPEAT_MODE_ALL ->
                _controlState.value =
                    _controlState.value.copy(repeatState = RepeatState.All)
        }
    }

    override fun onIsLoadingChanged(isLoading: Boolean) {
        if (isLoading) {
            _simpleMediaState.value =
                SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
            startBufferedUpdate()
        } else {
            stopBufferedUpdate()
            if (isResolvingUiHeld()) {
                _simpleMediaState.value =
                    SimpleMediaState.Loading(player.bufferedPercentage, player.duration)
                return
            }
            _simpleMediaState.value =
                when (player.playbackState) {
                    PlayerConstants.STATE_READY -> SimpleMediaState.Ready(player.duration)
                    PlayerConstants.STATE_ENDED -> SimpleMediaState.Ended
                    PlayerConstants.STATE_IDLE -> SimpleMediaState.Initial
                    else -> {
                        val current = player.currentPosition
                        if (current > 0L) {
                            SimpleMediaState.Progress(current)
                        } else {
                            SimpleMediaState.Initial
                        }
                    }
                }
        }
    }

    private fun holdResolvingUi(durationMs: Long) {
        val until = System.currentTimeMillis() + durationMs
        if (until > resolvingUiHoldUntilMs) {
            resolvingUiHoldUntilMs = until
        }
    }

    private fun isResolvingUiHeld(): Boolean = System.currentTimeMillis() < resolvingUiHoldUntilMs

    override fun startMediaService(
        context: Context,
        serviceConnection: ServiceConnection,
    ) {
        startService(context, serviceConnection)
    }

    override fun stopMediaService(context: Context) {
        stopService(context)
    }

    override fun setActivitySession(
        context: Context,
        cls: Class<out Activity>,
        service: IBinder?,
    ) {
        setServiceActivitySession(context, cls, service)
    }
}

private fun isAppInForeground(): Boolean {
    val appProcessInfo = RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(appProcessInfo)
    return appProcessInfo.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
