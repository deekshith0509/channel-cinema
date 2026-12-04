# Player capabilities

Documented contracts (plan section 8.2). The **Observed** columns stay empty until the Test Lab or the owner records a device result.

| Player | Package | Start position | Reports position | Reports completion | Playlist | Subtitles | Title | Observed |
|---|---|---|---|---|---|---|---|---|
| VLC | `org.videolan.vlc` | `position` (ms), `from_start` | `extra_position` | no (threshold) | no | `subtitles_location` | `title` | |
| MX Player free | `com.mxtech.videoplayer.ad` / `...ad.ActivityScreen` | `position` (int ms) | `position` | yes (`end_by`) | `video_list` | `subs`, `subs.enable` | `title` | |
| MX Player Pro | `com.mxtech.videoplayer.pro` / `...ActivityScreen` | `position` | `position` | yes | `video_list` | yes | `title` | |
| mpv | `is.xyz.mpv` | `position` (int ms) | `position` | yes (extras missing) | no | `subs`, `subs.enable` | none | |
| Just Player | `com.brouken.player` | MX-compatible (unverified) | `position` | no | no | `subs` | `title` | |
| Generic | any | no | no | no | no | no | no | |

Result parsing notes: VLC code `0` is only treated as "incompatible CPU" when the result carries VLC's own action or data; a bare `0` is `NoResult` because Android also uses it for Back.
