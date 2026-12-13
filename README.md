# Axtra YT Music Plugin

YouTube Music network source plugin for **Axtra MP**, built on [`axtra-network`](https://github.com/fahrez182/axtra-network) (SDK `0.3.0` / `versionCode 30`).

## Features

- **Full `NetworkSource` implementation**:
  - `search` for **Songs**, **Artists**, **Albums**, and **Playlists** (via YouTube Music `WEB_REMIX` InnerTube API).
  - `playlist` (up to 2,000 tracks), `album`, `artist` (with top songs, albums, `allSongs` playlist, `description`, and `related` artists), `song`, `similar` (radio queue via `RDAMVM`), `find` (cross-plugin ISRC + title/artist/duration matching), `feed` (YouTube Music Home + Liked Music), `lyrics` (timed LRC via `ANDROID_MUSIC` + plain text fallback), `video` (official artist music video `OMV` sky stream), `exportSettings`/`importSettings`, and `link` (`music.youtube.com`, `youtube.com`, `youtu.be`, `shorts`, `OLAK5uy_` albums, `ytmusic:`).
- **Direct plain-HTTP audio stream resolution** (`stream`):
  - Uses ArchiveTune-inspired multi-client fallback (`ANDROID_VR 1.65.10` → `VISIONOS` → `ANDROID_VR 1.61.48` → `IOS` → `ANDROID_VR 1.37` → `TVHTML5_SIMPLY`) with sticky last-working client, temporary failed-client backoff, preview filtering, and expiry caching.
  - Verifies each candidate URL with a plain HTTP `Range: bytes=0-1` probe (no custom headers) before returning it to Axtra MP so playback and seeking work reliably.
- **Lightweight Settings & Diagnostics screen**:
  - Plain Android Views (no Compose / AppCompat) accessible from Axtra MP's **Network** tab (`frb.axtra.network.action.SETTINGS`).
  - Configure audio quality (`Auto`, `High`, `Low`), preferred stream client, optional YouTube Music cookie, and run a live Search & Stream self-test.

## Building

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

To run the opt-in live integration test against YouTube Music:

```bash
./gradlew :app:testDebugUnitTest -DrunLiveTests=true --rerun-tasks
```

## Installing & Testing with Axtra MP

1. Install the built APK alongside Axtra MP.
2. Open Axtra MP → **Folder musik → Jaringan** → tap **YouTube Music** → **Izinkan**.
3. You can also test the provider directly via `adb`:

```bash
adb shell "content call --uri content://io.github.axtraplugins.ryzumi.ytmusic.source --method search --arg '{\"query\":\"daft punk\",\"kind\":\"SONGS\"}'"
```
