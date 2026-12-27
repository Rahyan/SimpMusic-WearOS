# SimpMusic-WearOS

Search YouTube Music, play it directly on your Wear OS watch and download music for when you're offline. You can do all three as a guest with just the watch app.

[Download the APKs](https://github.com/Rahyan/SimpMusic-WearOS/releases) · [Install and sign in](#install-and-sign-in) · [What's new in 0.4.1](docs/releases/0.4.1.md) · [Website](https://simpmusicwear.faceoff.watch/)

| Player | Controls | Queue |
| --- | --- | --- |
| <img src="asset/readme/0.4.1/watch-player.png" alt="War Hero by Don Toliver on the watch" width="240"> | <img src="asset/readme/0.4.1/watch-controls.png" alt="Watch player controls" width="240"> | <img src="asset/readme/0.4.1/watch-queue.png" alt="War Hero in the watch queue" width="240"> |

I started this as a Wear OS port of [SimpMusic](https://github.com/maxrave-dev/SimpMusic). I wanted to be able to leave my phone at home, connect my earbuds to the watch and still pick what to listen to. I've been testing it on my Galaxy Watch4 Classic with a Galaxy S23. Being able to turn the bezel to adjust the volume is still one of my favourite things about it.

## Install and sign in

You'll need to sideload the APKs from [Releases](https://github.com/Rahyan/SimpMusic-WearOS/releases). If you're updating, install them over your existing apps to keep your downloads, settings and listening history.

| Where | What to install |
| --- | --- |
| Wear OS watch | Pick one SimpMusic-WearOS APK. If you're unsure, use `arm-universal`. The smaller `arm64-v8a` and `armeabi-v7a` downloads are for watches running 64-bit and 32-bit Android respectively. |
| Android phone, optional | Install SimpMusic-Companion from the same release for sign-in, phone playback, watch controls and downloads to the watch. |

Open the watch app and try a search. If you're happy listening as a guest, you're done.

To use your YouTube Music library, sign in on the companion. On the watch, tap the account icon and choose Sync session from phone. If you have a personal and a brand profile, choose the one with your music. You can change it later under Settings → Watch YouTube profile in the companion. Phone playback has its own profile choice.

[ADB installation instructions](docs/building.md) · [More screenshots](#screenshots)

## On the watch

- Open Discover to browse recommendations or search for a song, album, artist or playlist. Your library also has liked songs, recent plays, podcasts and local playlists.
- Hold play/pause to seek. Pull up the player drawer for controls, lyrics and the queue. Tap a timed lyric to jump to that part of the song.
- Adjust volume with the bezel or crown. In Settings → Playback you can change the volume step or turn on battery saver.
- Add the playback tile or complication for quick access. The Music shortcuts tile can open a favourite playlist or shuffle your downloads.

### Taking music offline

Download a song, a playlist or your current queue. You can save the whole list or pick a smaller selection. Open Downloads on the watch to check progress, pause or retry downloads and see how much storage your music uses.

By default the watch waits for Wi-Fi and a charger. To change that, go to Downloads → Download settings → Connection → Any connection. You can also choose Low, Standard or High quality for new downloads and set a storage budget.

When you're ready to head out, open Downloads to see what's saved. Offline mode lets you browse your downloaded library and shuffle everything on the watch. [Offline music guide](docs/offline-playlists.md)

### If a song takes a while to start

When your watch gets its internet through your phone over Bluetooth, try Settings → Playback → Bluetooth playback help on the watch. The companion can look up the stream in the background. The watch still plays the music. It's off by default and you'll need 0.4.1 on both devices to use it. I put [my Watch4 Classic timings](docs/releases/0.4.1.md#how-long-did-it-take-to-start-playing) in the release notes.

YouTube can refuse a particular recording even if you're signed in. Use Find another version to replace that track and keep the rest of the queue. You can also save a replacement for a failed playlist download so it sticks on the next refresh.

## Phone apps

You can keep the music app you already use on your phone. The companion works on its own, and you can install it alongside the original SimpMusic app.

### In the companion

Choose Watch or Phone in the bottom dock. Watch lets you control what's playing on the watch. Phone streams directly on your phone, even when your watch isn't connected.

To carry on where you left off, choose Move to phone or Move to watch. Your queue, position, shuffle order and repeat setting come with you. Choose Show phone player or Show watch player if you just want to check the other player.

- Search, browse your library, edit playlists on the watch and manage downloads from your phone.
- Share a YouTube or YouTube Music link from another app to SimpMusic Companion. In Phone mode, tap Download to watch. In Watch mode, tap Download. The watch saves its own copy and you can keep listening on your phone. [Sharing a link](docs/companion.md#share-a-link)
- Build an offline mix from artists you like, set a listening length and optionally limit its size. The watch keeps the previous mix until the new one is ready.
- Pin music to the watch's Music shortcuts tile. Open Settings → Watch settings to change the player layout, colours and playback preferences. The watch can follow the companion's palette, including your wallpaper colours on Android 12 and up.

Downloads stay on the watch. The phone player needs an internet connection. [Companion guide](docs/companion.md)

## Rewind

I'm working on listening stats for 0.5.0. If you'd like what you listen to now to count, tap Save history when Rewind asks. It works as a guest too. Tap Not now to leave it off.

Each device asks once and keeps its own history. If you use your phone as a remote for the watch, enable history on the watch. If you listen on both, enable it on both. You can change your mind, pause saving or delete your history in Settings → Rewind. [What counts as listening time?](docs/listening-history.md)

## Screenshots

| Discover | Controlling the phone | Offline music |
| --- | --- | --- |
| <img src="asset/readme/0.4.1/watch-discover.png" alt="Discover on the watch" width="240"> | <img src="asset/readme/0.4.1/watch-remote.png" alt="The watch controlling War Hero on the phone" width="240"> | <img src="asset/readme/current/watch-downloads.png" alt="Midnight City available offline on the watch" width="240"> |

| Downloads | Storage |
| --- | --- |
| <img src="asset/readme/current/watch-downloads-overview.png" alt="Watch Downloads overview" width="240"> | <img src="asset/readme/current/watch-storage.png" alt="Saved music, other watch storage and free space" width="240"> |

| Companion player | Search |
| --- | --- |
| <img src="asset/readme/0.4.1/companion-player.png" alt="War Hero by Don Toliver on the phone" width="260"> | <img src="asset/readme/0.4.1/companion-search.png" alt="Search results for War Hero by Don Toliver" width="260"> |

| Shared link | Settings |
| --- | --- |
| <img src="asset/readme/0.4.1/companion-share.png" alt="Download to watch from the phone player after sharing a War Hero link" width="260"> | <img src="asset/readme/current/companion-settings.png" alt="Settings for colours, optional sign-in and the watch connection" width="260"> |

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

Captured on my Galaxy Watch4 Classic and Galaxy S23. The short scrolling watch views use [WearCapture](https://github.com/Rahyan/WearCapture). The [0.4.1 screenshots](asset/readme/0.4.1/README.md) feature War Hero by Don Toliver. The [earlier screenshots](asset/readme/current/README.md) feature Midnight City by M83.

## Compatibility

The watch builds support ARMv7 and ARM64. The companion requires Android 8.0 or newer. Both apps can check for updates in Settings → App updates. You can skip a release or turn off automatic reminders.

I'm planning to rename the project to Play-Off for 0.5.0. For now it's still SimpMusic. Keep installing updates over your existing apps.

YouTube changes can break playback or sign-in. If something goes wrong, [open an issue](https://github.com/Rahyan/SimpMusic-WearOS/issues/new/choose). Include your watch model, Android and app versions, what you tried and any error you saw. If playback is slow, let me know whether you were on Wi-Fi or using the phone's connection. Please leave cookies and tokens out of reports.

## Build it yourself

You need JDK 21, Android SDK 36, and the submodules. No Sentry account or release key is needed for a debug build.

```sh
git clone --recurse-submodules https://github.com/Rahyan/SimpMusic-WearOS.git
cd SimpMusic-WearOS
./gradlew --no-daemon :wearApp:assembleDebug :companionApp:assembleDebug
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

Each module writes its APK to its own debug folder.

```text
wearApp/build/outputs/apk/debug/wearApp-debug.apk
companionApp/build/outputs/apk/debug/companionApp-debug.apk
```

This fork uses `io.github.rahyan.simpmusicwear`. Debug builds add `.dev` and keep separate app data. For the watch and phone to communicate, the package IDs and signing certificates must match.

You can also build the full Android app with the watch bridge using `:app:assembleFossDebug`. It shares the companion's package ID, so installing one replaces the other. The companion includes its own player and handles the queue transfers described above. [Build and signing guide](docs/building.md)

## About this fork

This fork started from SimpMusic's Android codebase. I've brought over selected fixes from the upstream multiplatform project. [Upstream notes](docs/upstream-compatibility.md) track those changes and the differences between the projects.

## Credits

Built on [SimpMusic](https://github.com/maxrave-dev/SimpMusic) by maxrave-dev and its contributors. The shared media and extraction code also relies on the projects credited upstream, including [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) and [SmartTube](https://github.com/yuliskov/SmartTube).

This is an unofficial YouTube Music client. It isn't affiliated with Google or YouTube.

[GPL-3.0 license](LICENSE).
