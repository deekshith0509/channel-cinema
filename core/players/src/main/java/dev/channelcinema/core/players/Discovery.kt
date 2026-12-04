package dev.channelcinema.core.players

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.TransportKind
import org.json.JSONObject

/** Results the Test Lab observed on the device; override the documented contract per (package, versionCode). */
data class ObservedCapabilities(
    val startPosition: Boolean? = null,
    val reportsPosition: Boolean? = null,
    val reportsCompletion: Boolean? = null,
    val playlist: Boolean? = null,
    val subtitles: Boolean? = null,
    val title: Boolean? = null,
    val transportWorks: Map<TransportKind, Boolean> = emptyMap(),
) {
    fun flagsJson(): String = JSONObject().also { o ->
        startPosition?.let { o.put("startPosition", it) }
        reportsPosition?.let { o.put("reportsPosition", it) }
        reportsCompletion?.let { o.put("reportsCompletion", it) }
        playlist?.let { o.put("playlist", it) }
        subtitles?.let { o.put("subtitles", it) }
        title?.let { o.put("title", it) }
    }.toString()

    fun transportJson(): String = JSONObject().also { o -> transportWorks.forEach { (k, v) -> o.put(k.name, v) } }.toString()

    companion object {
        fun fromJson(flags: String, transports: String): ObservedCapabilities {
            val f = JSONObject(flags)
            val t = JSONObject(transports)
            fun b(k: String) = if (f.has(k)) f.getBoolean(k) else null
            return ObservedCapabilities(
                b("startPosition"), b("reportsPosition"), b("reportsCompletion"), b("playlist"), b("subtitles"), b("title"),
                TransportKind.entries.filter { t.has(it.name) }.associateWith { t.getBoolean(it.name) },
            )
        }
    }
}

object EffectiveCapabilities {
    /** Documented contract overridden by whatever the Test Lab observed. */
    fun resolve(documented: Capabilities, observed: ObservedCapabilities?): Capabilities {
        if (observed == null) return documented
        val working = observed.transportWorks.filterValues { it }.keys
        val transports = if (observed.transportWorks.isEmpty()) documented.transports else documented.transports.filter { it in working }
        val preferred = when {
            documented.preferredTransport in transports -> documented.preferredTransport
            transports.isNotEmpty() -> transports.first()
            else -> documented.preferredTransport
        }
        return documented.copy(
            startPosition = observed.startPosition ?: documented.startPosition,
            reportsPosition = observed.reportsPosition ?: documented.reportsPosition,
            reportsCompletion = observed.reportsCompletion ?: documented.reportsCompletion,
            playlist = observed.playlist ?: documented.playlist,
            subtitles = observed.subtitles ?: documented.subtitles,
            title = observed.title ?: documented.title,
            transports = transports.ifEmpty { documented.transports },
            preferredTransport = preferred,
            verified = true,
        )
    }
}

/** Known players that are installed, plus every other app that resolves ACTION_VIEW for a content URI with a video MIME type. */
class PlayerDiscovery(private val context: Context) {
    @Suppress("DEPRECATION")
    private fun installed(pm: PackageManager, pkg: String): InstalledPlayer? = try {
        val info = pm.getPackageInfo(pkg, 0)
        val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        InstalledPlayer(
            id = PlayerId.entries.firstOrNull { it.packageName == pkg } ?: PlayerId.GENERIC,
            packageName = pkg, label = label, versionName = info.versionName,
            versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
        )
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun discover(): List<InstalledPlayer> {
        val pm = context.packageManager
        val known = PlayerAdapters.known.flatMap { it.packages }.mapNotNull { installed(pm, it) }
        val knownPackages = known.map { it.packageName }.toSet() + context.packageName
        val probe = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://probe/video.mp4"), "video/*")
        val generic = pm.queryIntentActivities(probe, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it !in knownPackages }
            .mapNotNull { installed(pm, it) }
            .map { it.copy(id = PlayerId.GENERIC) }
        return known + generic
    }

    fun adapterFor(p: InstalledPlayer): PlayerAdapter = PlayerAdapters.forId(p.id, p.packageName) ?: GenericAdapter(p.packageName)
}
