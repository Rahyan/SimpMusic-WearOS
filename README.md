# SimpMusic-WearOS

SimpMusic for Wear OS. Browse and search YouTube Music, play directly on your watch, and download music to take with you. No sign-in required.

[Website](https://simpmusicwear.faceoff.watch/) · [Downloads](https://github.com/Rahyan/SimpMusic-WearOS/releases)

The watch has its own player, queue, library and downloads. The Android companion lets you search for music, browse and control the watch from your phone. It also handles optional YouTube sign-in. Choose Watch or Phone in the companion to listen on either device, and move the current queue between them.

## On the watch

- Browse Discover, search for music, and open albums, artists and playlists.
- If songs take a while to start over Bluetooth, try Settings → Playback → Bluetooth playback help. The companion can help find the stream in the background. The watch still plays it and works on its own.
- Access liked songs, recent plays, followed artists, podcasts and local playlists.
- An artwork-backed player with a circular progress ring, previous/next, like, audio output and volume controls. Hold play/pause to seek.
- Pull up the player drawer for controls, lyrics and the queue. Lyrics support translation and tapping a line to seek when timings are available.
- Download individual tracks, playlists or the current queue for offline listening. Keep all songs or choose a smaller selection; offline playback uses files verified to be fully downloaded on the watch.
- Choose Low, Standard or High audio quality for new downloads. Lower quality uses smaller source files when available.
- Manage downloads from the watch, with progress, pause and retry controls, optional size budgets and playlist refresh. [Offline music guide](docs/offline-playlists.md).
- Switch to offline mode for a library of downloaded music. Browse saved songs, albums and lists, or shuffle everything on the watch.
- Playback tile and complication, plus a Music shortcuts tile for songs, albums, playlists, offline mixes and Shuffle downloads.
- Find another version of a song that won't play, without replacing the rest of your queue. For failed collection downloads, save a recording choice that stays through future refreshes.
- Bezel volume control, with 1%, 2%, 5%, custom or system steps, and a battery saver option.

## Rewind

I'm working on listening stats for 0.5.0. If you'd like the music you play now to count, turn on [listening history](docs/listening-history.md) in Settings → Rewind on the device you listen on. It's off by default and works in guest mode too.

If you're using the phone to control music playing on your watch, enable it on the watch. If you listen on both, enable it on each one. The watch and phone keep separate histories. You can stop recording or delete history from the same screen.

## Phone apps

There are two choices:

- Companion: find music, play it on your phone or watch, move playback between them, and manage watch settings and downloads. Signing in is optional.
- Full phone app: the larger SimpMusic Android app with its original phone interface and the watch bridge. This is an optional source build; the companion has its own phone player.

The companion provides the Watch / Phone switch and confirmed queue handoff described here. Choose one on your phone. They use the same application ID, so installing one replaces the other. The watch and phone apps need matching application IDs and signing certificates for the connection to work.

This fork uses its own package name, `io.github.rahyan.simpmusicwear`, and can be installed alongside upstream SimpMusic. Debug builds add `.dev` and keep their own app data.

### In the companion

- Choose Phone for playback on the phone, including search, browsing, a queue and background media controls. A connected watch is not needed in this mode.
- Continue the current queue on the other device, keeping its position, shuffle order and repeat setting. You can also open the other player without moving anything.
- Change the watch’s colours, player layout, volume steps and playback preferences from Settings → Watch settings.
- Search for songs, albums, artists and playlists. Browse your watch library, open a track list, then play, queue or download music on the watch.
- Share a YouTube or YouTube Music link from your usual music app to SimpMusic Companion. You can download the song or playlist to your watch and keep listening on your phone. [How sharing works](docs/companion.md#share-a-link).
- Create local playlists on the watch from your phone. Add songs or albums, rename playlists and change their order without a YouTube account.
- Open Downloads to check watch storage, file progress and saved collections. Pause or retry a collection, change download settings or choose a different recording for a failed download.
- Pin music or Shuffle downloads to the watch's Music shortcuts tile.
- Set up offline artist mixes with a listening length and optional storage budget. They prepare while charging on Wi-Fi and keep the previous selection until the new files are ready.
- Open Settings for your account, watch preferences and colours. Choose a preset palette or use your phone's wallpaper colours on Android 12 and newer. The watch can follow the companion's palette too.

Watch mode uses the watch's connection and music session; Phone mode uses the phone's. Downloads stay on the watch. [Companion guide](docs/companion.md). Both apps can check for releases from Settings, or automatically when opened. You can skip a release or turn automatic reminders off.

## Screenshots

| Player | Controls | Queue |
| --- | --- | --- |
| <img src="asset/readme/current/watch-player.png" alt="Midnight City by M83 playing on the watch" width="240"> | <img src="asset/readme/current/watch-controls.png" alt="Watch player controls" width="240"> | <img src="asset/readme/current/watch-queue.png" alt="Midnight City in the watch queue" width="240"> |

| Discover | Offline music |
| --- | --- |
| <img src="asset/readme/current/watch-discover.png" alt="Discover on the watch" width="240"> | <img src="asset/readme/current/watch-downloads.png" alt="Midnight City available offline on the watch" width="240"> |

| Downloads | Storage |
| --- | --- |
| <img src="asset/readme/current/watch-downloads-overview.png" alt="Watch Downloads overview" width="240"> | <img src="asset/readme/current/watch-storage.png" alt="Saved music, other watch storage and free space" width="240"> |

| Companion player | Search |
| --- | --- |
| <img src="asset/readme/current/companion-player.png" alt="Midnight City by M83 playing on the phone" width="260"> | <img src="asset/readme/current/companion-search.png" alt="M83 search results in the companion" width="260"> |

| Shared link | Settings |
| --- | --- |
| <img src="asset/readme/current/companion-share.png" alt="Midnight City shared from YouTube to the companion" width="260"> | <img src="asset/readme/current/companion-settings.png" alt="Settings for colours, optional sign-in and the watch connection" width="260"> |

| Local playlists | Artist mixes |
| --- | --- |
| <img src="asset/readme/current/companion-playlist.png" alt="Editing the local Night drive playlist in the companion" width="260"> | <img src="asset/readme/current/companion-mix-setup.png" alt="Creating an M83 offline mix" width="260"> |

| Watch downloads from the phone | Phone playback settings |
| --- | --- |
| <img src="asset/readme/current/companion-downloads.png" alt="Download collections and storage in the companion" width="260"> | <img src="asset/readme/current/companion-phone-playback.png" alt="Phone streaming quality and sound settings" width="260"> |

<details>
<summary>Song details</summary>

<img src="asset/readme/current/watch-details-scroll.png" alt="Song details for Midnight City by M83" width="280">

</details>

Captured on my Galaxy Watch4 Classic and Galaxy S23. The short scrolling watch views use [WearCapture](https://github.com/Rahyan/WearCapture). These are 0.4.0 beta previews; [capture details](asset/readme/current/README.md).

## Install and sign in

Download the watch and companion APKs from the [releases page](https://github.com/Rahyan/SimpMusic-WearOS/releases).

For [0.4.1](docs/releases/0.4.1.md), install one watch APK over your current watch app. If you use the companion, update it too for Bluetooth playback help and Download to watch from shared links. You can keep using the watch on its own.

I'm planning to rename the project to Play-Off for 0.5.0. You can keep using SimpMusic in the meantime. Install updates over your existing apps so you keep your downloads, settings and listening history.

Choose the watch APK for your watch's Android ABI and the companion APK from the same release. The ARM universal watch APK supports both ARMv7 and ARM64, with a larger download.

1. Install the watch APK on your watch, then either the companion or full app on your Android phone. Use a matching pair from the same build.
2. Open the apps. You can browse, stream and download as a guest.
3. If you want to use your YouTube Music account, sign in on the phone, then tap the account icon on the watch and choose Sync session from phone.
4. Pick something to play on the watch, or choose Phone in the companion’s bottom dock. Move to phone/watch transfers playback; Show phone/watch player opens the other player without moving it.

If your Google login has several YouTube profiles, choose the personal or branded profile with your music library. The watch asks you to choose; you can also use Settings → Watch YouTube profile in the companion. Phone mode has its own Phone YouTube profile setting. Refreshing a session keeps your previous choice when that profile is still available.

YouTube can refuse individual recordings, even when you're signed in. Another version of the same song may be available.

For ADB install commands, isolated test builds and signing details, see [building and installing](docs/building.md).

If something breaks, [open an issue](https://github.com/Rahyan/SimpMusic-WearOS/issues/new/choose) with your watch model, Android version and app version. Please leave account cookies and tokens out of reports.

## Build it yourself

You need JDK 21, Android SDK 36, and the submodules. No Sentry account or release key is needed for a debug build.

```sh
git clone --recurse-submodules https://github.com/Rahyan/SimpMusic-WearOS.git
cd SimpMusic-WearOS
./gradlew --no-daemon :wearApp:assembleDebug :companionApp:assembleDebug
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

The APKs are written to:

```text
wearApp/build/outputs/apk/debug/wearApp-debug.apk
companionApp/build/outputs/apk/debug/companionApp-debug.apk
```

The full phone app is optional: build it with `:app:assembleFossDebug`. More build, test and release commands are in [docs/building.md](docs/building.md).

## Compatibility

The companion requires Android 8.0 or newer. Watch builds are available for ARMv7 and ARM64. I've been testing this on my Galaxy Watch4 Classic, with a Galaxy S23 for the companion. If you're using another watch, let me know how it goes.

Playback and sign-in depend on YouTube's services and can break when YouTube changes them.

## About this fork

I'm building this fork to bring SimpMusic to Wear OS, with an Android companion for finding music and controlling the watch. It uses the Android codebase, with selected fixes adapted from upstream's multiplatform project. [Upstream notes](docs/upstream-compatibility.md) track those changes and the differences between the projects.

## Credits

Built on [SimpMusic](https://github.com/maxrave-dev/SimpMusic) by maxrave-dev and its contributors. The shared media and extraction code also relies on the projects credited upstream, including [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) and [SmartTube](https://github.com/yuliskov/SmartTube).

This is an unofficial YouTube Music client. It isn't affiliated with Google or YouTube.

[GPL-3.0 license](LICENSE).
