package com.maxrave.media3.history

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.Player
import com.maxrave.common.ListeningProfiles
import com.maxrave.common.bridgeDigest
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ListeningHistoryState(
    val enabled: Boolean = false,
    val hasStore: Boolean = false,
    val busy: Boolean = false,
    val error: Boolean = false,
    val showInvitation: Boolean = false,
)

/** Process-local control shared by settings and the local playback engine. No network or service. */
class ListeningHistory internal constructor(
    private val invitation: SharedPreferences? = null,
    openDatabase: () -> ListeningDatabase,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val db by lazy(openDatabase)
    private val writes = Mutex()
    private val status = MutableStateFlow(ListeningHistoryState(busy = true))
    val state = status.asStateFlow()
    private var configured = ListeningDatabase.Config()
    private var client: Client? = null
    private var profiles: Job? = null
    private var recorder: ListeningRecorder? = null
    private var generation = 0L

    private class Client(
        val player: Player,
        val device: String,
        val profiles: ListeningProfiles,
        val loggedIn: Flow<String?>,
        val downloaded: (String) -> Boolean,
    )

    init {
        configure(opening = true) { config() }
    }

    // The flag only remembers the decision. The history database is the sole source
    // of consent. Dismissing never creates it, and erasing history never resets the flag.
    fun dismissInvitation() {
        if (!state.value.showInvitation || state.value.busy) return
        rememberChoice()
        status.value = status.value.copy(showInvitation = false)
    }

    fun acceptInvitation() {
        val current = state.value
        if (!current.showInvitation || current.busy || current.error || current.hasStore) return
        configure(fromInvitation = true) { enable(true) }
    }

    private fun rememberChoice() {
        invitation?.edit()?.putBoolean(ANSWERED, true)?.apply()
    }

    fun setEnabled(enabled: Boolean) {
        if (!status.value.busy) configure { enable(enabled) }
    }

    fun deleteHistory() {
        if (!status.value.busy) configure(discard = true) { erase() }
    }

    // All callbacks enter on Main. Queue the last span before the settings change. In particular,
    // deleting waits for earlier writes and invalidates pending profile callbacks before returning.
    private fun configure(
        discard: Boolean = false,
        opening: Boolean = false,
        fromInvitation: Boolean = false,
        change: ListeningDatabase.() -> ListeningDatabase.Config,
    ) {
        status.value = status.value.copy(busy = true, showInvitation = fromInvitation)
        stop(if (discard) null else Boundary.DISABLED)
        val ticket = ++generation
        scope.launch {
            try {
                val (next, ask) = writes.withLock {
                    withContext(Dispatchers.IO) {
                        val config = db.change()
                        // Existing histories, including paused ones, already reflect a choice.
                        val unanswered = opening && !config.exists &&
                            runCatching { invitation?.getBoolean(ANSWERED, false) == false }.getOrDefault(false)
                        if (!opening) rememberChoice()
                        config to unanswered
                    }
                }
                configured = next
                status.value = ListeningHistoryState(next.enabled, next.exists, showInvitation = ask)
                observe()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(ticket)
            }
        }
    }

    internal fun attach(player: Player, device: String, profiles: ListeningProfiles, loggedIn: Flow<String?>,
        downloaded: (String) -> Boolean) {
        scope.launch {
            stop(Boundary.RELEASE)
            client = Client(player, device, profiles, loggedIn, downloaded)
            observe()
        }
    }

    internal fun detach(player: Player) {
        scope.launch {
            if (client?.player !== player) return@launch
            stop(Boundary.RELEASE)
            client = null
        }
    }

    private fun observe() {
        val current = client ?: return
        if (!status.value.enabled || status.value.busy || status.value.error) return
        val ticket = generation
        val salt = configured.salt
        profiles = scope.launch {
            try {
                combine(current.loggedIn.distinctUntilChanged(), current.profiles.selected()) { login, rows ->
                    val signedIn = when (login) {
                        DataStoreManager.TRUE -> true
                        DataStoreManager.FALSE -> false
                        else -> null
                    }
                    listeningProfile(salt, signedIn, rows)
                }.distinctUntilChanged().flowOn(Dispatchers.Default).collect { profile ->
                    if (ticket != generation || client !== current) return@collect
                    recorder?.stop(Boundary.PROFILE)
                    recorder = profile?.let {
                        ListeningRecorder(current.player, scope, it, current.downloaded) { span, downloaded ->
                            write { save(span, current.device, downloaded) }
                        }.also { listener -> listener.start() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(ticket)
            }
        }
    }

    private fun stop(reason: Boundary?) {
        profiles?.cancel()
        profiles = null
        val previous = recorder
        recorder = null
        previous?.stop(reason)
    }

    /** Keep the existing queue transfer ID as a local join key. No history is added to the wire. */
    fun handoff(payload: org.json.JSONObject, response: org.json.JSONObject) {
        val incoming = when (payload.optString("operation")) {
            "pause" -> false
            "commit" -> if (response.optBoolean("newlyCommitted")) true else return
            else -> return
        }
        val id = payload.optString("transfer")
        scope.launch {
            recorder?.handoff(incoming) { play ->
                write { link(bridgeDigest(id), incoming, play) }
            }
        }
    }

    private fun write(action: ListeningDatabase.() -> Unit) {
        val ticket = generation
        scope.launch {
            try {
                writes.withLock { withContext(Dispatchers.IO) { db.action() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(ticket)
            }
        }
    }

    private fun fail(ticket: Long) {
        if (ticket != generation) return
        generation++
        // Keep the last confirmed preference visible so an opt-out can be retried on a full disk.
        status.value = ListeningHistoryState(enabled = configured.enabled, hasStore = true, error = true,
            showInvitation = status.value.showInvitation)
        stop(null)
    }

    companion object {
        private const val ANSWERED = "answered"
        @Volatile private var instance: ListeningHistory? = null
        fun get(context: Context): ListeningHistory = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: ListeningHistory(app.getSharedPreferences("rewind_invitation", Context.MODE_PRIVATE)) {
                ListeningDatabase(app)
            }.also { instance = it }
        }
    }
}
