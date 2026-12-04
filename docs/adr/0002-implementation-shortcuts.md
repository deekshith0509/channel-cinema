# 0002 - Implementation shortcuts taken to ship one build

Status: accepted

- **FTS tokenizer:** `unicode61 remove_diacritics=1` instead of `=2`. Option 2 needs SQLite 3.27+, and `minSdk 26` devices ship older SQLite, so Room would fail to create the table.
- **No Hilt:** dependencies are wired by hand in `AppGraph`. Fewer annotation-processing steps, same behavior.
- **No AboutLibraries:** the licenses screen is not built yet; licenses are listed in `docs/BUILDING.md`.
- **UI lives in `:app`:** the `:feature:*` modules were dropped from the build. Screens are split by file instead (`AuthScreens`, `Browse`, `Details`, `Misc`).
- **Built-in player controls:** Media3's stock `PlayerView` controller (speed, audio, subtitle menus) instead of a custom overlay.
- **API credentials:** may be entered at runtime (encrypted with an Android Keystore key) when the build has none. The build-time path in plan section 20.3 still works and takes precedence.
- **Single account:** one TDLib slot (`main`). The account switcher is not implemented.
- **TdApi shape differences** found against the pinned commit: `topicId` is a `MessageTopic` object; `RestrictionInfo` holds only `restrictionReason`; `MessageProperties` exposes `canBeSaved` plus `hasProtectedContentByCurrentUser/OtherUser`; `FirebaseAndroid` login code delivery cannot work without Google services, so the UI tells the user to pick another delivery method.
