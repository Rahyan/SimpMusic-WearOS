package com.maxrave.simpmusic.wear.offline

import android.content.Context
import com.maxrave.common.Config
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.*
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

class OfflineLibrary(context: Context) {
    private val context = context.applicationContext
    suspend fun tracks(): List<Track> {
        val ready = OfflineMode(context).refreshReady(forceMetadataRepair = true)
        return GlobalContext.get().get<SongRepository>().getDownloadedSongs().first().orEmpty()
            .filter { it.videoId in ready }.map { it.toTrack() }.distinctBy { it.videoId }
    }
    suspend fun play(handler: MediaPlayerHandler, tracks: List<Track>? = null, shuffle: Boolean = false) {
        val selection = if (tracks == null) this.tracks() else {
            val ready = OfflineMode(context).refreshReady()
            tracks.filter { it.videoId in ready }
        }
        val chosen = if (shuffle) selection.shuffled() else selection
        require(chosen.isNotEmpty()) { "No fully downloaded music is available yet." }
        withContext(Dispatchers.Main.immediate) {
            handler.resetSongAndQueue()
            handler.setQueueData(QueueData.Data(chosen, chosen.first(), "wear_downloads", "Downloaded music", PlaylistType.PLAYLIST, null))
            handler.loadMediaItem(chosen.first(), Config.PLAYLIST_CLICK, 0)
        }
    }
}
