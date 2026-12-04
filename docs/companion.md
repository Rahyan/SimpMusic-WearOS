# Using the companion

The companion has two player modes. Watch controls music playing on your watch. Phone plays music directly on your phone, with its own queue and background media controls. Install matching watch and companion builds to use both together, then pair them through your phone's Wear OS app. Phone playback also works without a connected watch.

## Switch between phone and watch

Use Watch / Phone in the bottom dock. When a transfer needs a choice, the dialog offers Move to phone/watch to transfer playback, or Show phone/watch player to open the other player without moving it. An empty source opens the other player directly. If both devices already have the same queue, switching moves active playback without asking you to import it again. Selecting an already playing destination opens its player and leaves it playing.

On the watch, pull up the player controls and choose the phone icon to transfer the queue. The phone icon beside Search in Discover opens phone controls without moving playback. The phone-player view has a watch icon to bring playback back.

A transfer keeps the queued tracks, current occurrence, position, shuffle order and repeat mode. The destination prepares silently before the source pauses. A failed preparation leaves the source playing. If a lost connection makes the result uncertain, playback can stay paused; check the other device before resuming. Pause an already playing destination before transferring to it.

Both apps need 0.4.0 for handoff. Each device resolves streams using its own session; handoff does not copy account cookies or downloaded audio. Tracks downloaded on the watch stay there. The phone needs an internet connection for its player. If Android prevents a background start, open the companion on your phone and retry; Open companion on the watch does this too.

Phone queues are saved locally and reopen paused. The phone’s volume buttons control phone output using Android’s system steps. In the watch’s phone-player view, the bezel and volume buttons control phone volume. Return to Watch mode for the watch’s own output controls.

## Find music

Open Browse to browse recommendations or the selected device’s library. In the library, choose Songs, Albums, Artists or Playlists to see your liked music and followed artists. The same categories filter music searches. Open an artist to see songs and releases, or open a collection to choose its tracks.

In Watch mode, browsing uses your watch's connection and music session. Keep the watch connected to your phone and online. Phone mode uses your phone's connection and session instead. You can browse, stream and download without signing in. If you want to use your YouTube Music account, open Settings to sign in and sync.

Choose Play on watch or Play on phone to replace that device’s current queue, Add to queue to append music, or Download to prepare it on the watch. Collection actions require complete track details. Radio and endless queues may reject manual additions. Playlist and album downloads appear as collections in Downloads on the watch; individual songs appear under Saved tracks. There is no fixed 100-song download cap. Wi-Fi, charging and storage settings on the watch still apply. A confirmation means the request was accepted, not that every download has finished.

Results load in pages. If a page cannot load, you can retry or refresh the results from the bottom of the list. Very large lists show up to 256 entries; search for a specific item to narrow them down. Opening a song or collection puts its artwork and watch actions first. Back returns to browsing, including after rotating your phone.

## Share a link

In YouTube or YouTube Music, share a song or playlist and choose SimpMusic Companion. You can also paste its link into the companion's search field. The link opens a preview; choose an action when you're ready. Opening a link does not start playback or replace the queue by itself.

YouTube watch, short, live and playlist links are supported. A song link that also includes playlist context selects the song. Unsupported links show an explanation. When your watch is disconnected, reconnect it to load the preview.

Pasted links can include longer sharing parameters; text searches are limited to 200 characters. If a command gets no confirmation, check the watch before trying it again: playback or a queue change may already have happened.

A track can appear in search and still be refused by YouTube. The player shows an error and lets you retry. Another version of the same song may play; signing in doesn't guarantee access to a refused recording.

## Colours

The companion’s launcher icon follows your chosen palette too. Android’s themed icons use your system wallpaper palette when enabled in a compatible launcher. Some launchers take a moment to refresh an icon; an existing home-screen shortcut may need adding again.

Open Settings → Colours to choose a preset, or Phone wallpaper on Android 12 and newer. The choice is saved and applies to the player, music browser, controls and sign-in screen. Layouts and button shapes stay the same.

Music browsing and shared-link actions require an updated watch build as well as the companion. Older watch builds remain usable for their existing player controls and show an update message when browsing is requested.


## Settings

The gear at the top opens Settings. Account sign-in, session sync, watch selection and connection diagnostics live here, along with the colour setting. Back returns to the tab you were using. Your watch keeps the player, queue and download controls.

## Local playlists

Open Library → Playlists and choose New playlist. Save a name, then find songs or albums in Browse and choose Add to playlist. Playlists are stored on the watch and do not need an account.

Open a playlist in Library to rename it, move tracks earlier or later, or remove entries. Save your changes before adding more music. If the playlist changed on the watch while you were editing, refresh it before saving again. Local editing accepts up to 100 tracks; linked YouTube playlists and larger lists are read-only here. Deleting a playlist keeps its downloaded songs.

## Music shortcuts

Choose Pin to tile on a song, album, local playlist or offline mix, then choose one of four slots. Add Music shortcuts to the Tile carousel on your watch. Tap a slot to start its selection, including when the app is closed. Playing a shortcut replaces the current queue. Songs and online collections need an internet connection; an offline mix uses its completed watch downloads.

New shortcut tiles start with Shuffle downloads in the first slot. Existing pins are kept, and clearing a slot keeps it empty. You can pin Shuffle downloads from Downloads too.

Use Library → Shortcuts to inspect or clear slots. Removing a playlist or mix can leave its shortcut unavailable; clear that slot or pin something else.

## Offline artist mixes

In Library → Offline mixes, choose New offline mix. Give it a name, enter one to three artists separated by commas, and pick a 30, 60 or 90 minute target. New mixes start with No limit for storage. Open Storage budget if you want an estimated 64, 128 or 256 MB cap. Existing mixes keep their saved budget. Estimates follow your watch’s download quality; actual file sizes vary. Up to three mixes can be saved, each with up to 100 tracks. Mixes share the watch’s eight offline-collection slots with kept playlists.

The watch looks for music by those artists and rotates its selection daily. Preparation waits for unmetered connectivity, charging and sufficient storage. The actual selection can be shorter than the target when there are too few suitable results or the size limit is reached. The watch's download policy and shared automatic-download budget also apply. Changing the global policy to Any connection can allow queued transfers to continue away from Wi-Fi or the charger.

A replacement becomes the current mix once its downloads finish. Unavailable recordings are skipped, so a mix can be shorter than requested. Until then, the previous selection stays available. If every new recording fails, the old selection stays in place. For your first mix, Play ready music lets you listen to verified downloads while the remaining songs prepare. The companion shows how much music is available and how many tracks are ready.

Once the replacement is ready, the app can retire old files downloaded for that mix. Manual downloads, other saved collections and queued music stay protected. Removing a mix stops its refreshes and keeps downloaded files. Automatic rotation is experimental.

## Find another version

If a recording fails, choose Find another version on the companion player or watch error screen. Open a matching result, check its artist and duration, then choose Use this version. This replaces the current track and keeps the rest of the queue. It never switches recordings automatically. If the current track changes while you are choosing, search again for that track. A search match still depends on YouTube being willing to serve it.

## Watch downloads

The Downloads tab shows storage and file progress on the selected watch. Open a saved queue, playlist, album or mix to see its tracks, waiting reason and failed recordings. Pause or retry collections, choose a song limit, change the queue's size budget or stop keeping a collection offline. Completed files stay on the watch when you stop a collection. Artist mixes keep their own length and size settings in Library → Offline mixes.

All download files includes individual songs as well as collection files. Retry an individual failure here. The collection-wide controls leave individual requests alone. Track lists load 20 at a time; this does not cap the number of downloads.

For a failed collection track, Find another version lets you search matching recordings. Check a result, then choose Save and download. The choice is saved for that collection and survives refreshes. Use original recording removes it. No recording is changed automatically.

The same page holds the watch's download connection policy, optional automatic-download budget and cleanup setting. Offline mode switches the watch to downloaded music only and pauses browsing, downloads and refreshes. It removes undownloaded tracks from the current queue without changing the watch's radios. Turn it off to resume interrupted downloads; deliberately paused collections stay paused. [Offline music guide](offline-playlists.md).

## YouTube profiles

A Google login can include a personal YouTube profile and one or more branded profiles. When several profiles are available, the watch waits for an explicit choice. Open Settings → Watch YouTube profile or Phone YouTube profile in the companion, depending on the selected player, or choose on the watch. Pick the profile that contains your playlists. A session refresh keeps the previous selection if that profile is still available.

## Volume

Open Settings → Playback → Volume steps on the watch. Choose 1%, 2%, 5%, System or Custom. Custom accepts a whole percentage from 1 to 100. Bezel, watch buttons and companion volume controls use the same setting. Fine steps combine a native volume step with attenuation in SimpMusic's player; other apps retain their system volume controls. Hardware limits and Bluetooth volume behaviour still apply.

## App updates

Open Settings → App updates to check manually. Automatic checks run when you open the app, at most once a day, and can be disabled here. Later snoozes a reminder for a day. Skip this release stops reminders for that version; a newer release can prompt again. A manual check still shows an available release you skipped.

The watch has the same settings and can open the release's downloads page on your paired phone. APK installation stays manual. Update checks use GitHub's public API and release manifest; account cookies and music sessions are not sent to GitHub. A watch in app offline mode does not check online until you turn that mode off. Update preferences are saved separately on each device.

## Watch settings from your phone

Open Settings → Watch settings to change the selected watch’s colours, player layout, volume steps, battery saver, playback and privacy preferences. Switches respond when you tap them, with a small indicator while the watch confirms the change. If it cannot confirm, the previous value returns with an explanation. Use Refresh from watch after making changes directly on the watch. Both apps need the 0.4.0 update for these controls. Download policy, quality, budgets and cleanup stay in the Downloads tab.

Settings → Phone playback has streaming quality, volume normalization and silence skipping for music played on the phone. Choose Automatic, Data saver or Best available. Quality changes apply when a stream is resolved; they do not replace buffered or cached audio. Available formats depend on the recording. Watch download quality is a separate setting.

Phone playback uses standard decoding by default for equalizer compatibility. Open system equalizer opens your phone's audio-effects panel, if it provides one. Hardware audio offload is an optional setting for lower-power decoding on supported phones. Leave it off if your equalizer has no effect. Normalize volume and Skip silence use standard decoding while enabled. These settings apply to the running player without restarting the app; watch decoding is separate.

Settings → Colours offers SimpMusic, Ocean, Forest, Sunset, Orchid and Monochrome palettes. Choose Phone wallpaper for Android’s palette on Android 12 or newer. On the watch, Settings → Appearance → Watch colours → Follow phone uses the companion’s colours. Open the companion once to sync them. The watch keeps the last palette when disconnected; before its first sync it uses Ocean blue.

Watch settings are grouped into Appearance, Playback, Your account, Download settings and App updates. Colours, player layout and volume steps have selection lists. Toggle settings use switches.

Guest browsing starts with English/US catalog defaults. An explicitly saved region or language is kept. YouTube can also use your network location and account activity when selecting recommendations.
