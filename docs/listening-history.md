# Listening history for Rewind

When you open SimpMusic normally, Rewind will ask if you'd like to start saving your listening history for 0.5.0. Tap Save history to start on that device. If you listen on both the watch and the phone, each one asks separately.

Tap Not now or go back to leave history off. The app remembers that you've answered, even if you later delete your history. To change your mind, open Settings → Rewind and turn on Save history on the watch or Save listening history in the Android companion.

You can do this as a guest. History starts when you turn it on. Your library, downloads and YouTube history can't tell us how long you actually listened, so there's no backfill. The stats screen is planned for 0.5.0.

## What counts

The player that's playing the song keeps the history. If you control the watch from the phone, the watch counts the time. Bluetooth playback help on the phone doesn't change that.

Listen for ten seconds, skip ahead a minute, then listen for another ten seconds and you'll have twenty seconds of listening time. Pauses, buffering and time spent in a queue don't count. Replaying a song counts as another play. The app measures player activity, so it can't tell whether your headphones are in your ears or the sound is muted.

## Privacy and deletion

History is off by default. When it's on, the device keeps a record of songs, artists, albums, when you listened and for how long. It separates guest sessions and YouTube profiles on that device. Everyone using guest mode on the same device shares one guest history. The setting applies to all profiles on that installation.

Rewind doesn't send these records to YouTube, the other device or a server. The watch's Settings → Playback → Report playback option still controls whether the app sends listening-time updates to YouTube. There's no cloud backup or history sync in 0.4.1.

Turn the switch off to stop saving and keep what you already have. Settings → Rewind → Delete history turns it off and clears all profiles' Rewind history on that device. Your downloads, playlists, other device and YouTube account stay as they were. Clearing app data or uninstalling also removes your local history. Install updates over the existing app to keep it.

## Reading the data in a later version

- Both players use the same version 1 SQLite schema in `noBackupFilesDir/rewind.db`. Keep the filename and migrate it in place when the schema changes. Avoid opening a missing file for reads. The first opt-in creates it.
- `ListeningDatabase.totals` returns listening time, distinct plays and unique recordings for one profile in a UTC window. The query clips spans at the window edges. A play across midnight can appear in both days, so use a single query for weekly or lifetime play counts.
- Read `spans` for one `profile` at a time. Guest is `guest`. A signed-in profile uses a hash of a random installation salt and the existing account and channel key. Raw account identifiers and credentials aren't written to Rewind. Deletion clears the salt. Profile hashes aren't portable across installations.
- Each row is a stretch of uninterrupted playback. Sum `listened_ms` for listening time. Count distinct `play_id` values for local plays, since pauses, seeks and buffering can produce several rows for one play. Apply any minimum listening threshold to the whole play. A `track_id` identifies a recording and can appear in multiple plays.
- Use the half-open interval from `started_utc_ms` to `started_utc_ms + listened_ms` for timeline overlap, splitting at day or activity boundaries as needed. `offset_minutes` is the local UTC offset at the start. `from_ms` and `to_ms` are media positions. Listening duration comes from the monotonic clock and is independent of seeking or playback speed.
- `device` is watch or phone. `downloaded` indicates a complete download in the player cache at the start of that play. Null means unknown. It doesn't measure network traffic. Titles, artists and albums are best-effort metadata and may be empty.
- Checkpoints update the same span ID roughly once a minute during playback. A row marked `interrupted` contains only the time observed so far. A process kill can lose the last stretch. Never extend a row to the next launch.
- `transfers` stores a digest of the existing handoff ID, its direction and the local play ID. For any future opt-in combined view, only join matching outgoing and incoming links for the same recording with actual spans on both devices. A cancelled transfer or a paused queue that never starts can leave an unmatched link. Never count links as plays. A device with history off sends no history and saves no links.

## Checking the upgrade to 0.5.0

Keep the version 1 fixture in `RewindStorageTest` unchanged when updating the database. It creates a 0.4.1 file from frozen SQL, then opens it through the current reader with history both on and off. Check the profile salt, listening totals, interrupted checkpoint, handoff and deletion. Run it again with the 0.5.0 reader before shipping that version.

On an isolated Android test device, run `./gradlew :media3:connectedDebugAndroidTest`. The suite uses synthetic profiles and silent audio. Its large history test also logs file size and query times under `RewindCheck`. Run UI checks on separate watch and phone installs. Upgrade over the existing installation, reopen the app and check that a paused history stays paused, a deleted history stays deleted and an active history resumes without counting the time the app was closed.
