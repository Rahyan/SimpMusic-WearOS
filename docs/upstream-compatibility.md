# Upstream compatibility

Latest SimpMusic comparison: December 3, 2026. The NewPipe extractor was updated on December 10. Earlier Android compatibility work was reviewed in October.

This fork keeps SimpMusic's Android codebase for the Wear app, the small companion and the optional full phone app. Upstream now uses a multiplatform app and a separate core repository. Keeping up means reviewing both repositories and adapting changes to the Android interfaces used here.

The fork is not fully merged with upstream. The table below records what was compared, and the next section records what was actually brought over.

## Compared revisions

| Repository/ref | Revision |
| --- | --- |
| [SimpMusic main / v2.7.0](https://github.com/maxrave-dev/SimpMusic/commit/30a8614ab5849f0d7f33b29b8292c04a532d5898) | `30a8614ab5849f0d7f33b29b8292c04a532d5898` |
| SimpMusic dev | `f18dac0c2a0e6df6f8e9353edb26cd9f5a9b08a7` |
| [Core pinned by main](https://github.com/maxrave-dev/core/tree/36db877b583bd262f70d716bb5db81366c9dd256) | `36db877b583bd262f70d716bb5db81366c9dd256` |
| Core pinned by dev | `36db877b583bd262f70d716bb5db81366c9dd256` |

The application revisions and their core pins were read directly from GitHub. Core was compared at those pinned revisions.

## Adapted fixes

| Upstream change | What changed here |
| --- | --- |
| Core `5d3fb4c`: publish paused seeks | ExoPlayer position discontinuities reach the domain listener, and paused seeks publish their position immediately. Both playback apps use this handler. |
| Core `d519c3b`: audio-only downloads | Video thumbnail work and downloads run only when video is enabled. Fully downloaded audio can play without a downloaded video. |
| Core `1e1cacd`: session activity at creation | The media service creates its launch pending intent before an activity binds. |
| Core `25bed8b`: playlist entry identity and continuation | Playlist-scoped setVideoIds, bare/VL identity compatibility, modern and legacy continuation parsing, and complete page walks. Failed or repeated continuations cannot report a partial sync as complete. |
| Core `c53896f` / `8f53f61`: shuffle insertion and movement | Preserve the shuffled sequence and played prefix, protect explicit Play next entries, and remap moved or removed indices in the ExoPlayer adapter. |
| Core `8c849cd`: rotating diagnostics | Private rotating files, bounded background writes, release debug suppression and redaction of credentials, structured payloads and signed URLs. Vendor logging still needs its own review. |
| Core `b9f4cea`: radio queue policy and history trimming | Explain why Add to queue is unavailable for radio/endless queues. Keep Play next available. Trim played history in batches while preserving duplicate track IDs, the current index and the queue mirror. |
| Core `0a84b19`: failed downloads must not report completion | Reject bad HTTP status, incomplete byte ranges, empty or truncated data, and mismatches with any known HTTP/format length. Preserve cancellation, deliver the final result even to a busy consumer, and replace a transfer target only after the new file is complete. Export stops on failed transfer or conversion and reports completion after tagging. |
| Core `36db877`: system EQ sessions | Adopt valid-session checks and the required package field on session closure. Add explicit ownership of replacement sessions for this fork's single-player adapter. Phone decoding defaults to standard PCM, following upstream's non-offloaded effects path, with an optional live offload setting. |

The failed-download export row concerns phone file exports. Watch downloads use Media3's cache and separate complete-file verification. The temporary-file guarantee applies to each transfer target, not the whole export/conversion pipeline.

Shared metadata imports also preserve watch-owned downloads, play history and local membership changes during phone synchronization. These adaptations do not change the Room schema or introduce a destructive migration.

## What remains separate

- Multiplatform storage and UI: moving them across requires mapping the account, queue, database and platform adapters first. Wear Compose and the existing Android Room schema remain in use.
- Newer core features: live-broadcast metadata/download refusal, complete-cache browsing and smart downloads need parser, model or retention-policy work. Comments, replies and dislike status have not been imported.
- Video and crossfade: upstream's first-frame callbacks and crossfade are outside this watch player. Its player uses artwork and audio controls.
- Built-in audio effects: upstream's ten-band EQ, crossfade and other PCM processors have not been imported. This fork exposes the phone's system EQ and keeps watch offload separate from phone decoding preferences.
- Build upgrades: JDK 21, Java target 17 and SDK 36 are retained with AGP 8.11.1 and Kotlin 2.2.20. Update Kotlin, AGP, Compose and KSP together, with fresh debug and minified checks.
- Extractor updates: [NewPipe 0.27.1](https://github.com/TeamNewPipe/NewPipeExtractor/releases/tag/v0.27.1) is integrated, including the newer signature parser and WEB-only token provider API. Token generation serializes access to its visitor context. MediaService fallback preferences initialize before the first cipher service is created, including requests that reach it before the SmartTube fallback. These services remain lazy. A different client profile is not a permanent fix for YouTube stream restrictions. Sustained playback, retries and restricted media still require runtime checks.
- Native dependencies: Python and FFmpeg are isolated in the full phone app's `:nativeMedia` module. Wear retains V8 for its extractor fallback. Release packaging checks ARM payloads and 16 KB support for 64-bit native libraries.

## Validation and future updates

For a shared-code change, run the common, scraper, Wear and companion unit tests and compile the full phone app. Build and lint debug and minified watch/companion variants. Check release manifests, native payloads, matching package names and signing certificates. Debug preview activities must stay out of release APKs. Commands are in [building.md](building.md).

The [maintainer release checklist](release-checklist.md) covers build, signing, device and data-preservation checks. Record validation against the exact source revision and APKs being released.

For the next upstream update, record the application revision and its core pin, identify the behavior being fixed, adapt it to this fork, and add a regression where it protects meaningful behavior. Keep unrelated storage or UI migrations in a separate change so their data and device checks can be reviewed properly.
