# Device test checklist

Every row is `NOT RUN` unless the Auto column says otherwise. Fill the Owner columns during the device pass.

| Check | Expected | Test Lab result (auto) | Owner result | Notes |
|---|---|---|---|---|
| Login: code, 2FA, email code, QR | Reaches Home | NOT RUN | | |
| Logout wipes data | Sources and watch state gone | NOT RUN | | |
| Pick channel/group/forum topic/private/Saved | Source appears in Library | NOT RUN | | |
| Add `@username`, `t.me` post link, invite preview and join | Works; join only on tap | NOT RUN | | |
| Catalog first page, backfill, live new/edit/delete | Updates without refresh | NOT RUN | | |
| Filters, sorts, local search, server search | Correct results | NOT RUN | | |
| Sponsored card in a channel | Card labeled Sponsored when Telegram returns any | NOT RUN | | |
| External play per player: start uncached, seek, pause 5 min, lock screen, Back, completion, resume, Stop | Streams; Stop halts download | NOT RUN | | |
| Protected item | External disabled; built-in only; screenshots blocked | NOT RUN | | |
| Built-in player: tracks, speed, subtitles | Works | NOT RUN | | |
| Watch state, Continue Watching, Watch Later, queue, bookmarks, series | Correct | NOT RUN | | |
| Downloads: start, play offline, delete | Works | NOT RUN | | |
| Sync between two devices | Progress appears after Sync now | NOT RUN | | |
| Wi-Fi only, low-storage dialog, airplane mode mid-stream, process kill | Recovers | NOT RUN | | |
| HTTP transport suite (Test Lab) | All PASS | PASS on JVM (43 tests); on-device NOT RUN | | |
