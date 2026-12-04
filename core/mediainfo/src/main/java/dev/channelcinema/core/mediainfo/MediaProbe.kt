package dev.channelcinema.core.mediainfo

import android.content.Context
import android.media.MediaCodecList
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MetadataRetriever
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.channelcinema.core.playback.TdlibDataSource
import dev.channelcinema.core.playback.ManagedSession
import dev.channelcinema.core.playback.TgStreamUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.guava.await
import org.json.JSONArray
import org.json.JSONObject

data class ProbeResult(val json: JSONObject, val durationMs: Long?)

object Compatibility {
    private val FFMPEG_AUDIO = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_TRUEHD)

    fun hasDecoder(mime: String): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }

    /** Labeled hints only; they are not guarantees. */
    fun builtInHint(video: String?, audio: List<String>): String {
        if (video != null && !hasDecoder(video)) return "\u2717 ${video.substringAfter('/')} not supported on this device"
        val ffmpeg = audio.any { it in FFMPEG_AUDIO && !hasDecoder(it) }
        return if (ffmpeg) "\u2713 audio via FFmpeg" else "\u2713"
    }

    fun externalHint(audio: List<String>): List<String> = buildList {
        add("VLC/mpv: likely \u2713 (software decoding)")
        if (audio.any { it == MimeTypes.AUDIO_AC3 || it == MimeTypes.AUDIO_E_AC3 || it.startsWith("audio/vnd.dts") }) add("MX: AC-3/DTS may need MX's custom codec")
    }
}

/** On-demand metadata probe over [TdlibDataSource] (§12.2). */
@UnstableApi
class MediaProbe(private val context: Context, private val sessions: (String) -> ManagedSession?) {
    suspend fun probe(sessionId: String, token: String, timeoutMs: Long = 20_000): ProbeResult = withContext(Dispatchers.Main) {
        val factory = DefaultMediaSourceFactory(context).setDataSourceFactory(TdlibDataSource.Factory(sessions))
        val item = MediaItem.fromUri(TgStreamUri.build(sessionId, token))
        val retriever = MetadataRetriever.Builder(context, item).setMediaSourceFactory(factory).build()
        try {
            withTimeout(timeoutMs) {
                val groups = retriever.retrieveTrackGroups().await()
                val timeline = retriever.retrieveTimeline().await()
                val window = androidx.media3.common.Timeline.Window()
                val dur = if (timeline.windowCount > 0) timeline.getWindow(0, window).durationMs.takeIf { it > 0 } else null
                val o = JSONObject()
                val video = JSONArray(); val audio = JSONArray(); val subs = JSONArray()
                for (i in 0 until groups.length) {
                    val f = groups[i].getFormat(0)
                    val j = JSONObject().put("codec", f.codecs ?: "").put("mime", f.sampleMimeType ?: "").put("lang", f.language ?: "")
                    when {
                        MimeTypes.isVideo(f.sampleMimeType) -> video.put(j.put("w", f.width).put("h", f.height).put("fps", f.frameRate.toDouble()).put("hdr", f.colorInfo?.colorTransfer))
                        MimeTypes.isAudio(f.sampleMimeType) -> audio.put(j.put("ch", f.channelCount))
                        MimeTypes.isText(f.sampleMimeType) -> subs.put(j)
                    }
                }
                o.put("container", "").put("video", video).put("audio", audio).put("subtitles", subs).put("durationMs", dur ?: -1)
                ProbeResult(o, dur)
            }
        } finally {
            retriever.close()
        }
    }
}
