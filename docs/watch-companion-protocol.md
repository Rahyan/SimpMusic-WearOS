# Watch companion protocol

Protocol v2 uses `/simpmusic/watch/companion/request` and `/simpmusic/watch/companion/response`. The application ID and signing certificate must match between phone and watch. Transport success means delivery only; a positive response means the watch applied the operation.

## Requests and responses

Each request carries `protocolVersion`, a UUID `requestId`, `action` and an object `payload`. Responses echo request/action and include `ok`, a user-readable message, timestamp and optional data. Pending requests match the source node, request ID and action. Registration occurs before sending; cancellation, delivery failure and timeout release the waiter. Late/unmatched responses cannot replace the companion's current player state.

Requests are limited to 100,000 bytes. The watch serializes mutations and keeps a bounded, two-minute replay cache for command responses. A new playback-state poll is read-only and bypasses that mutation queue. A process restart clears the replay cache; clients should not blindly retry a transport toggle after an unknown outcome.

## Bluetooth playback help (0.4.1)

This optional lookup has a separate Wear Data Layer request path, `/simpmusic/guest-lookup/v1`. A compatible phone advertises `simpmusic_guest_lookup_v1`. The watch selects one nearby, reachable node. The phone checks that the sender is nearby too. The companion can handle a request in its background listener without opening its player.

The watch tries the native guest provider first. When enabled, phone help can start after a recoverable failure or a 2.2 second stall on a Bluetooth internet route. Offline mode, an explicit proxy and a warm watch web session exclude this lookup. The phone uses a separate guest session and handles one request at a time. It has 6.5 seconds to respond. The watch allows up to 8.5 seconds for discovery, transfer and local verification. A failed assist leaves the ordinary watch providers available.

The request is at most 512 bytes and contains the recording ID, playback nonce and locale. The reply is at most 64 KiB and contains track metadata and temporary audio URLs. The watch checks the recording, nonce, HTTPS media origin, route and a later audio range before using the result. The request does not transfer account credentials, change the active player or use the command replay cache. Keep reply bodies out of logs and persistent messages. A missing setting in an older watch’s settings response hides only this switch.

## Player state and remote control

`playback_state` returns metadata, artwork, playing/buffering state, position/duration, availability of next/previous, volume and a queue window of at most 40 entries. Queue indices refer to the full queue. `queueRevision` hashes the ordered track IDs. The companion measures freshness and interpolates progress from a matched live reply's phone-monotonic receipt. Controls expire after 15 seconds without a fresh receipt; saved, duplicate or older snapshots cannot renew it. Polling occurs every three seconds only while the companion is visible; a disconnected/stale watch is shown explicitly. This freshness check does not compare the phone and watch wall clocks.

`remote` supports play/pause, next, previous, bounded seek, volume, queue play/remove/move and existing handoff commands. Seek carries the displayed `videoId`; the watch rejects it if playback has advanced to another track. Queue mutations carry `queueRevision`, `index` and `videoId`. The watch rejects a changed queue before acting and returns a fresh snapshot. This also disambiguates repeated appearances of the same track by position.

Player snapshots can include an optional `failure` code: `SIGN_IN_REQUIRED`, `UNAVAILABLE` or `RESOLUTION_FAILED`. Older watches omit it; unknown values are ignored. The code selects fixed display text rather than forwarding an extractor's raw message. `SIGN_IN_REQUIRED` reflects an upstream access response, not a requirement to use playback or a guarantee that signing in will fix it; the player displays a neutral recording-unavailable error. A new track, successful preparation or explicit retry clears the failure. A successful play command acknowledges the request; stream preparation can still fail afterwards.

The companion explicitly selects one watch when several are connected; controls and logout are never broadcast. It displays applied, rejected or unconfirmed outcomes, and locks repeat control taps while a command is pending.

## Companion music browsing

The additive v2 actions `catalog` and `catalog_command` let the companion browse the watch's catalogue and session. Watch mode uses the watch’s extractor. Phone mode reuses the shared playback and extraction modules on the phone. Both apps must support these actions; an older watch returns an unsupported-action response, which the companion presents as an update requirement.

`catalog` accepts `HOME`, `LIBRARY`, `SEARCH`, `OPEN` or `PAGE`. Search includes a query of 1–200 characters and a `SONG`, `ALBUM`, `ARTIST` or `PLAYLIST` kind. Open includes a typed item identifier. Library uses the same kind filter to read the watch's local liked songs, albums, playlists or followed artists. Identifiers and result metadata are bounded before crossing the bridge.

Results use node-scoped, opaque snapshot cursors. A snapshot expires after five minutes; at most six snapshots and 256 items per snapshot are retained in memory. Each page carries at most 40 items, and its encoded UTF-8 data stays below 80,000 bytes. `nextOffset` is -1 at the end. Unknown, expired and other-node cursors are rejected; clients refresh rather than combining unrelated snapshots. A limited collection is described explicitly instead of silently implying all items were returned.

The companion reuses up to 12 loaded routes for back navigation. Its cache expires after four minutes, before the watch cursor deadline, and loading another page does not extend that lifetime. Switching watches discards the cache. A new saved phone session or an explicit session-sync/sign-out attempt resets browsing state and navigation history. Refresh fetches a new snapshot.

Result snapshots are cleared on session changes and sign-out. Each read captures a cache revision before loading session identity; invalidation rejects both pending results and stale cursor reads. The watch rechecks the session identity before retaining an online result, and session import/logout clears snapshots before and after the mutation. Catalogue pages are not written to the companion's last-response diagnostics or logs, and read replies do not occupy the watch's mutation replay cache.

`catalog_command` includes an item and `PLAY`, `QUEUE` or `DOWNLOAD`. The watch resolves the identifier again before applying the command; phone-provided titles and artwork are not the source of truth. Collection actions require complete, valid details. Queue additions use existing finite/endless queue policy checks. Playlist and album downloads use the offline-playlist scheduler; albums are saved as fixed selections under `album_` identifiers. Individual songs use manual audio downloads. Existing watch network, charging and storage policies remain in force, and no audio file is transferred through the companion. Collection actions have no fixed 100-track download ceiling; the separate local-playlist editing limit still applies.

Catalogue reads have a 25-second work timeout; commands have a 30-second timeout and use the existing request replay cache. A timed-out command is an unknown outcome, not proof it was undone. The companion displays that distinction and does not automatically replay a user action.

### Saved playlists (0.4.2)

Tile launches and companion play requests share the same watch command. The watch checks the saved selection and verifies completed files before replacing the queue. A saved playlist can be playable even if YouTube has more pages.

The companion sends `paged` for local playlist reads and edits. It checks the playlist ID, offsets, total and revision while loading pages of 100 entries. Edits specify the positions to keep in the original snapshot, in the new order. Equal song IDs at different positions are independent. Older editors retain the 100-entry limit.

When the watch advertises `copyPreview`, the phone requests `PREVIEW_PLAYLIST_ADD`. It displays the available count and whether the source is partial before the user chooses a destination. The watch checks both `sourceRevision` and the destination revision when adding songs. An older phone cannot silently copy an incomplete online collection.

## Session lifecycle

`sync_session` validates/imports the phone session before acknowledging it. `logout` removes watch accounts and Spotify tokens without deleting local music. A successful companion logout then clears its phone session/WebView storage. An unsuccessful connected-watch logout preserves the phone session for retry. Without a connected watch, clearing the phone session explicitly says the watch still needs signing out.

An explicit logout marker prevents watch startup from immediately requesting automatic relogin. Background library synchronization never sends session cookies; session refresh remains explicit. A valid subsequent account import clears the marker.

## Library synchronization

The full phone app's worker visits every connected watch. `status` returns a persistent watch `libraryGeneration`; per-node fingerprints include that generation so a reinstall/data reset resends the library. Fingerprints contain all serialized metadata, independent of collection ordering; ordered track arrays retain their order.

Changed collections are sent in resumable batches of 60 items. Each item must receive an applied acknowledgement before the batch manifest is sent. A `reconcile` manifest includes category, full-collection SHA-256 revision, offset, IDs and a `complete` flag. Watch manifest progress persists across process restart, rejects skipped/changed pages, and accepts a repeated last page after a lost acknowledgement. The final acknowledged manifest alone permits membership removal; incomplete pages never do. The watch caps an accumulated manifest at 10,000 distinct entries.

The worker stores a completed fingerprint only after final reconciliation is acknowledged. Failed/unconfirmed operations request a WorkManager retry. Successful intermediate pages store a cursor and also request continuation. Retries use linear one-minute backoff; the periodic schedule remains six hours. Existing charging/unmetered policies still apply.

Ownership is scoped to the importing phone. Pre-existing watch-local favorites are not claimed by a phone. Reconciliation only removes imported likes/follows; another phone's owned membership protects an entry. Rows, listening history and downloaded files are retained. Partial Room metadata updates exclude local download state, history and membership timestamps. Phone download metadata never asserts that a file exists on the watch.

Local watch favorite/follow edits now record a separate explicit intent. A watch-local unlike remains unliked when an importing phone still likes the item, and a watch-local like survives phone reconciliation. Imported mutations carry coroutine origin context so they do not create local overrides. This resolves that membership conflict locally; it does not upload the watch's changes to YouTube or the phone library.

## Offline queue

The optional `offlinePack` in a playback-state response reports a persistent pack revision, total/verified-ready track counts, ready duration, download policy and message. Optional `active`, `failed`, `paused`, `trackLimit`, `budgetMb` and `sourceTotal` fields describe progress and watch-side settings. Zero for either limit means all songs or no optional size cap. Older responses without these fields remain compatible. The companion keeps the offline panel visible when the live player queue is empty.

`prepare_offline_queue` carries the displayed `queueRevision` and `chargingOnly`. The watch rejects a changed queue and validates its track metadata. It retains the full selection and applies the saved optional song limit and new-download budget; the former 100-track and 512 MB pack ceilings are removed. Duplicate queue entries download once. Preparation replaces the saved selection, while existing completed files remain available. The actual Media3 download policy persists across restart: unmetered network plus charging, or connected network when disabled, with device-storage-not-low required for either; this policy affects all watch downloads.

`retry_offline_queue` and `play_offline_queue` carry `packRevision`, rejecting a replaced pack. Retry submits durable WorkManager requests. Queue and collection dispatch share a bounded set of outstanding requests and account for remaining transfer bytes and persisted reservations before requesting more files. Normal batch refill uses a fixed interval and successor work; failure backoff is reserved for scheduling errors. Completion requires a completed audio download record and the full corresponding cache range; database download flags alone never establish pack readiness. Play rebuilds the queue from verified-ready audio and keeps it finite even with Endless queue enabled. The watch queue screen can prepare a saved selection independently; Downloads and the tile provide quick start. Scheduling/background service resumption and sustained offline playback remain physical runtime release checks.

## Download centre and offline mode

The additive `music_tools` operations `DOWNLOADS`, `DOWNLOAD_ACTION`, `DOWNLOAD_VERSIONS` and `DOWNLOAD_REPLACE` require the matching 0.4 watch build. `DOWNLOADS` returns compact collection summaries, verified ready counts, native-index file states and bytes, storage totals and download settings. An optional collection `id` and nonnegative `offset` request up to 20 track rows. `nextOffset` is -1 at the end. The virtual `files` collection includes individual and collection-owned requests. It does not expose collection pause, limit or stop operations.

Collection writes include the displayed `id` and `revision`; stale revisions are rejected. Actions include pause, retry, limit and stop, queue budget, global automatic budget/cleanup/connection policy, offline-mode toggle and explicit individual-file retry. Collection-wide pause/retry leaves manual transfers alone. `DOWNLOAD_VERSIONS` searches public matching recordings without downloading them. `DOWNLOAD_REPLACE` revalidates the original, collection revision and candidate metadata before saving a per-original mapping. Omit `item` to clear a choice. Acknowledgement confirms the saved choice/request, not completed media.

Download status and version-search reads do not invalidate catalogue cursors. Responses remain below the existing 80,000-byte music-tools limit and carry only public track metadata and download/storage state. No audio, session cookies or stream URLs are included. The companion polls only while its Downloads screen is started and no command/dialog is pending.

Download status adds `savedMusicBytes` for unique, verified completed audio. `cacheBytes` includes the physical download cache, including unfinished files; `freeBytes` and `totalBytes` describe the watch's data volume. Clients keep completed-music size unknown when an older response omits the new field. Paged track replies include the accepted `offset`; a page beyond a shortened list is clamped to its last existing page.

Artist mixes accept `budgetMb=0` for no optional mix-size cap, alongside 64, 128 and 256 MB. New companion mix drafts use zero; existing stored budgets are preserved. Selection estimates use the current watch download quality. The shared download budget and free-space reserve remain independent protections.

Offline mode is persisted on the watch. It pauses native transfers and collection workers, guards catalogue/media network access and serves catalogue requests from verified saved music. Changing the mode invalidates catalogue cursors. The current queue is pruned to verified files. A durable interruption list lets mode exit resume interrupted transfers without retrying unrelated failures or unpausing saved selections. It does not change device radios or disconnect the Data Layer.

Mix publication checks the saved collection revision before replacing a generation. Paused collections and app offline mode defer publication and cleanup. Native failure timestamps distinguish a previous failed request from the result of a newly chosen recording. Rotating a mix retires its actual sync-owned recording IDs, while shared, manual and queued files remain protected. Mixes use their own length and size settings rather than a generic prefix limit.

### Profiles and download quality

`ACCOUNTS` returns a revision, `selectionRequired` and compact profile rows (`id`, `name`, `identifier`, `selected`). `SELECT_ACCOUNT` requires an ID and that exact revision. Session cookies are not returned by these operations. Ambiguous sign-ins remain pending until the user chooses a profile.

`DOWNLOADS` includes `quality` (`low`, `standard`, `high`). `DOWNLOAD_ACTION` with `action=quality` and a valid quality changes only the preference for new requests. The watch persists each request's quality and selected encoding separately; changing the global preference does not rewrite a pending download.

Playback `volume` and `maxVolume` remain a ratio, now reported as the effective app setting out of100 on the watch. Remote volume commands follow the watch's selected preset, custom percentage or native-system step. Update checks use the public release API independently of the music/account protocol; opening downloads on the phone uses AndroidX RemoteActivityHelper.

### Watch preferences and companion colours

The additive `settings` action accepts `operation=get` (the default) or `operation=set` with one allowlisted `key` and `value` from `WatchSetting`. It never exposes a generic preference writer. Responses carry `settingsVersion=1`, confirmed `values`, and whether a valid phone palette is saved. These operations do not read or send sessions, cookies, media or account identifiers. Writes share the native watch settings stores and the request mutex. Older watch apps return the existing unsupported-action response; the companion asks for an update.

The companion publishes opaque primary, secondary and tertiary ARGB colours as a compact `palette` JSON string in a persisted Data Item at `/simpmusic/appearance/palette`. The watch validates the payload and caches it. It applies that palette only when Follow phone is selected, keeping black watch backgrounds. Fetching already-synced Data Items covers installations/restarts without requiring the phone to change its colours again. A missing palette falls back to Ocean blue. Publishing runs when the normal companion UI starts or its palette changes; design previews do not publish.


## Phone playback and handoff

The companion advertises `simpmusic_phone_player_v1`. Requests to its `playback_state` and `remote` actions with `phonePlayer=true` address the companion’s own player. Legacy generic phone-media controls keep their existing meaning. Playback snapshots add optional `shuffle`, `repeatMode` and `liked` fields. The watch’s phone-player view polls only while visible, projects progress from a monotonic receipt, expires controls after 15 seconds, and sends bezel events to phone volume rather than changing watch volume.

`playback_handoff` has its own `version=1`, an opaque transfer ID and an `operation`. Tickets are scoped to the requesting node and expire after inactivity. Source `capture` returns a queue header; `page` returns bounded metadata pages. Destination `begin`, `chunk` and `prepare` validate and stage the complete queue paused. Source `pause` then freezes the latest position. Destination `commit` seeks to that frame and confirms READY/playing, including the foreground media service for a playing transfer. Source `finish` releases ownership. Paused transfers stay paused.

Queues retain duplicate occurrences, the current index, exact shuffle permutation, repeat mode and playlist labels. Metadata pages contain at most 40 tracks and 55,000 UTF-8 bytes. The full transfer has resource bounds of 10,000 entries and 4 MB; larger transfers fail explicitly. Nothing is silently truncated. Checksums, queue generations and current-track checks reject edits during preparation. A playing destination must be paused first.

Lost commit replies are resolved through `status`. Recovery calls destination `cancel` before source `resume`. A cancelled candidate restores the destination’s previous queue paused. If cancellation cannot be confirmed, the source remains paused and the UI says to check the other device. Duplicate commits do not replay audio. An unrelated destination queue is never stopped by a stale cancellation.

Each device resolves its own media and uses its own session. Handoff transfers public queue metadata only; it carries no cookies, signed stream URLs, access tokens or audio files. Downloads remain on the watch. Incoming transfer responses are excluded from account-expiry handling and general last-response diagnostics. Foreground-service restrictions can require opening the companion; the watch offers a user-triggered link to its phone-player screen.

The phone engine starts lazily. Its private queue file stores metadata and order, with position saved separately; a restart restores it paused. No startup restore autoplays an old phone queue. Transfers hold a bounded partial wake lock and release it on completion, failure or cancellation. Viewing remote controls does not hold that lock.
