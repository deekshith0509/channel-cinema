# Channel Cinema

An Android app that streams videos from your Telegram channels, groups, and chats directly to MX Player, VLC, mpv, Just Player, or the built-in player — no full download required.

## Features

- **Stream without waiting** — TDLib streams file bytes on demand; playback starts as soon as the first segment arrives.
- **External player support** — MX Player, VLC, mpv, Just Player, and any player accepting `video/*` intents. Transport uses a local HTTP server (127.0.0.1) for compatibility with apps that don't support content:// URIs.
- **Built-in player** — ExoPlayer/Media3 with PiP, background audio, sleep timer, speed control, brightness/volume gestures, bookmarks, next-up, seek-by-drag, and jump-to-time.
- **Browse & search** — full-text search (FTS4), filter by file type, duration, size (< 100 MB / 100 MB–1 GB / 1–2 GB / > 2 GB), watched state, and sort by date, name, size, or duration.
- **Continue watching** — resume position tracked per video, persisted across sessions.
- **Watch Later / Lists** — save items for later, manage lists.
- **Offline index** — message history is indexed into a local Room database; browsing is instant without hitting the network again.
- **Multiple sources** — channels, groups, private chats, forum topics, Saved Messages.
- **Cache policy** — configurable keep/delete-on-stop; LRU janitor with reserved headroom.
- **Login** — phone + code, QR code, two-step verification, email code, password recovery.

## Requirements

- Android 8.0 (API 26) or higher — `arm64-v8a`, `armeabi-v7a`, or `x86_64`
- A Telegram account

## Install (beta)

1. Download the latest APK from [Releases](../../releases).
2. Enable *Install from unknown sources* in your device settings if prompted.
3. Install and open the app.
4. On first launch you will be asked for a Telegram `api_id` and `api_hash`. Get a free pair at [my.telegram.org](https://my.telegram.org) → API development tools → Create application. This takes under a minute and is required by Telegram for any third-party client.
5. Log in with your phone number (or scan a QR code from the official Telegram app).

## Building from source

See [`docs/BUILDING.md`](docs/BUILDING.md) for full instructions. Short version:

```bash
# Prerequisites: JDK 17, Android SDK (platform 35, NDK 27.2.12479018, CMake 3.22.1), gperf

# 1. Build TDLib (cached after first run)
bash scripts/build-tdlib.sh

# 2. Set credentials in local.properties (or enter them in the app on first launch)
echo "tg.apiId=YOUR_ID"   >> local.properties
echo "tg.apiHash=YOUR_HASH" >> local.properties

# 3. Build
./gradlew assembleProdDebug     # debug APK
./gradlew assembleProdRelease   # release APK (minified + shrunk)
```

The built APK lands in `app/build/outputs/apk/prod/`.

## Release pipeline

Pushing a semver tag triggers `.github/workflows/release.yml`:

1. Builds (or restores) TDLib from cache.
2. Assembles a signed, minified `prodRelease` APK.
3. Publishes it as a GitHub pre-release.

Required repository secrets:

| Secret | Description |
|---|---|
| `TG_API_ID` | Telegram API id |
| `TG_API_HASH` | Telegram API hash |
| `SIGNING_KEYSTORE_BASE64` | Base64-encoded JKS/PKCS12 keystore |
| `SIGNING_KEY_ALIAS` | Key alias inside the keystore |
| `SIGNING_KEY_PASSWORD` | Key password |
| `SIGNING_STORE_PASSWORD` | Keystore password |

```bash
# Tag and push to trigger a release
git tag v1.0.0
git push origin v1.0.0
```

## Architecture

```
:app
 ├─ :core:telegram       TDLib client, auth, indexer, eligibility checker
 ├─ :core:playback        PlaybackCoordinator, SessionManager, StreamService (FGS)
 ├─ :core:players         External player adapters and discovery
 ├─ :core:streaming       TdFileStreamer, AvailableRanges, cache policy
 ├─ :core:transport-http  Local HTTP server (byte-range, keep-alive)
 ├─ :core:transport-content  ContentProvider transport
 ├─ :core:database        Room + FTS4 DAOs
 └─ :core:model, :core:tdlib, :core:mediainfo, :core:sync
```

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for details.

## Known limitations

- One account per install; restart required after logout.
- TDLib writes streamed bytes to disk; completed videos occupy full size until the cache janitor runs.
- Telegram may rate-limit downloads for non-Premium accounts.
- HLS adaptive quality, storyboard previews, and in-app quality switching are not implemented.

## Licenses

| Component | License |
|---|---|
| TDLib | BSL-1.0 |
| AndroidX Media3 / ExoPlayer | Apache-2.0 |
| OpenSSL 1.1.1 | OpenSSL/SSLeay |
| ZXing | Apache-2.0 |
| Coil | Apache-2.0 |
| Room / Jetpack | Apache-2.0 |
