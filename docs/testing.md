# Testing

```bash
./gradlew :core:model:test :core:streaming:testDebugUnitTest :core:transport-http:testDebugUnitTest \
          :core:players:testDebugUnitTest :core:playback:testDebugUnitTest
```

Last run: 111 tests, 0 failures (model 27, streaming 14, transport-http 43, players 27, playback 17 at the time they were written; see the Gradle report for current counts).

Not automated yet: indexer, eligibility and auth tests with a fake TDLib client; Room DAO tests; all instrumented tests (provider/proxy descriptor, `callingPackage` enforcement, ExoPlayer, Compose UI) because no emulator was available; Telegram test-DC integration (`scripts/run-testdc.sh` is a placeholder).

In-app Test Lab: Settings → Diagnostics → Test Lab runs the HTTP transport suite (HEAD, ranges, offsets over 4 GB, 416, multi-range, bad token, POST) against a synthetic 6 GB source and exports a Markdown report.
