# Known limitations

- TDLib writes streamed bytes to disk; a fully watched video occupies its full size on storage until the cache janitor runs.
- Start position, position, and completion reporting depend on each player and version. Documented contracts are in `player-capabilities.md`.
- HLS adaptive quality, storyboard previews, in-app quality switching, and chat subtitle lookup are not implemented.
- Telegram video ads overlay is not implemented; sponsored message cards are shown.
- One account per install; restart required after logout.
- Streaming downloads use a plain `DownloadFile` call; interrupted downloads are not resumed after process death.
- Telegram may rate-limit download speed for non-Premium accounts.
- Android lint, detekt, and ktlint were not run.
