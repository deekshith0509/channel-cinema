# Architecture

```text
:app  (AppGraph wiring, Compose screens, MainActivity external-player launcher)
 ├─ :core:telegram       TdClient/TdGateway, AuthManager, ChatCache, MessageClassifier,
 │                        Indexer, EligibilityChecker, TdFileUpstream
 ├─ :core:playback        PlaybackCoordinator, SessionManager, StreamService (mediaPlayback FGS),
 │                        PlaybackService (Media3), TdlibDataSource
 ├─ :core:players         Adapters (VLC, MX, mpv, Just, Generic), discovery, effective capabilities
 ├─ :core:streaming       ByteSource, TdFileStreamer, AvailableRanges, CachePolicy, DiskGuard,
 │                        StreamingConfig, synthetic sources (no TDLib dependency)
 ├─ :core:transport-http  LoopbackServer (127.0.0.1, byte-range, keep-alive) + RangeParser
 ├─ :core:transport-content  StreamProvider (ContentProvider, proxied file descriptors)
 ├─ :core:database        Room (FTS4), DAOs, VideoFilter, VideoQueries, SeriesRepository
 ├─ :core:mediainfo, :core:sync, :core:model, :core:tdlib
 └─ :testing              FakeUpstream, in-memory database helpers
```

## Key seams

- `FileUpstream` decouples `TdFileStreamer` from TDLib. `TdFileUpstream` is the production implementation; `FakeUpstream` is used in unit tests.
- `TdGateway` is the sole TDLib entry point, keeping auth, indexing, and eligibility testable with fakes.
- `ManagedSession` implements both `ContentStream` and `HttpStream`. `SessionManager` owns URI grants, grace timers, and the stop sequence.
- Streamers are shared per file id and reference-counted (`retain` / `release`).

## Transport selection

External players use the local HTTP transport (`http://127.0.0.1:PORT/…`) by default. This avoids the binder-proxy freeze that affects `content://` URIs on devices with aggressive OEM process hibernation (e.g. Transsion/MediaTek). The ContentProvider transport remains available as a fallback.

## Streaming internals

`TdFileStreamer` maintains a single TDLib download window per file. Competing readers (e.g. a container parser probing the header and footer simultaneously) are managed with a hysteresis grace period (`SWITCH_GRACE_NANOS`) to prevent the download cursor from thrashing between regions before either has time to complete.

## Foreground service

`StreamService` runs as `foregroundServiceType="mediaPlayback"` with a `WifiLock` (FULL_HIGH_PERF) to prevent the radio from sleeping during playback. The Media3 `PlaybackService` runs alongside it for the notification player.
