package dev.channelcinema.core.database

import dev.channelcinema.core.model.SeriesParser

/** Groups indexed videos into series (§11.5). User overrides are never touched. */
class SeriesRepository(private val db: AppDatabase) {
    suspend fun regroup(accountId: Long, chatId: Long, topicId: Long) {
        val candidates = db.videos().autoSeriesCandidates(accountId, chatId, topicId)
        data class Parsed(val v: VideoEntity, val name: String, val normalized: String, val s: Int?, val e: Int?, val p: Int?)
        val parsed = candidates.mapNotNull { v ->
            SeriesParser.parse(v.title, v.fileName)?.let { Parsed(v, it.name, it.normalizedName, it.season, it.episode, it.part) }
        }
        val groups = parsed.groupBy { it.normalized }.filterValues { it.size >= 2 }
        val inGroup = HashSet<Long>()
        for ((normalized, members) in groups) {
            val series = db.series().findByName(accountId, chatId, topicId, normalized) ?: SeriesEntity(
                accountId, db.series().nextId(accountId), chatId, topicId, members.first().name, normalized, userCreated = false,
            ).also { db.series().upsert(it) }
            for (m in members) {
                inGroup += m.v.messageId
                val v = m.v
                if (v.seriesId != series.seriesId || v.season != m.s || v.episode != m.e || v.part != m.p) {
                    db.videos().setSeries(accountId, chatId, v.messageId, series.seriesId, m.s, m.e, m.p, false)
                }
            }
        }
        for (v in candidates) {
            if (v.messageId !in inGroup && v.seriesId != null) db.videos().setSeries(accountId, chatId, v.messageId, null, null, null, null, false)
        }
        db.series().pruneEmpty(accountId)
    }

    suspend fun assign(accountId: Long, chatId: Long, topicId: Long, messageId: Long, seriesName: String?, season: Int?, episode: Int?, part: Int?) {
        if (seriesName.isNullOrBlank()) {
            db.videos().setSeries(accountId, chatId, messageId, null, season, episode, part, true)
            return
        }
        val normalized = SeriesParser.normalize(seriesName).ifEmpty { seriesName.trim().lowercase() }
        val series = db.series().findByName(accountId, chatId, topicId, normalized) ?: SeriesEntity(
            accountId, db.series().nextId(accountId), chatId, topicId, seriesName.trim(), normalized, userCreated = true,
        ).also { db.series().upsert(it) }
        db.videos().setSeries(accountId, chatId, messageId, series.seriesId, season, episode, part, true)
    }
}
