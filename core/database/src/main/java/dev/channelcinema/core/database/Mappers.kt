package dev.channelcinema.core.database

import dev.channelcinema.core.model.Bookmark
import dev.channelcinema.core.model.DownloadItem
import dev.channelcinema.core.model.Source
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.VideoList
import dev.channelcinema.core.model.WatchState

fun VideoEntity.toModel() = VideoItem(
    accountId, chatId, messageId, topicId, mediaKey, fileIdCache, kind, confidence, title, caption, fileName, mimeType, ext,
    sizeBytes, durationSec, width, height, supportsStreaming, date, editDate, albumId, thumbUniqueId, thumbFileIdCache, minithumb,
    hasSpoiler, isProtected, startTimestamp, hasAlternatives, hasStoryboard, deleted, mediaReplacedAt, seriesId, season, episode,
    part, seriesUserOverride,
)

fun VideoItem.toEntity() = VideoEntity(
    accountId, chatId, messageId, topicId, mediaKey, fileIdCache, kind, confidence, title, caption, fileName, mimeType, ext,
    sizeBytes, durationSec, width, height, supportsStreaming, date, editDate, albumId, thumbUniqueId, thumbFileIdCache, minithumb,
    hasSpoiler, isProtected, startTimestamp, hasAlternatives, hasStoryboard, deleted, mediaReplacedAt, seriesId, season, episode,
    part, seriesUserOverride,
)

fun SourceEntity.toModel() = Source(accountId, chatId, topicId, type, title, username, photoUniqueId, isFavorite, hidden, accessState, defaultPlayerId, addedAt, lastOpenedAt)

fun Source.toEntity() = SourceEntity(accountId, chatId, topicId, type, title, username, photoUniqueId, isFavorite, hidden, accessState, defaultPlayerId, addedAt, lastOpenedAt)

fun WatchStateEntity.toModel() = WatchState(accountId, chatId, messageId, mediaKey, positionMs, durationMs, completed, source, playerId, updatedAt, lastPlayedAt)

fun WatchState.toEntity() = WatchStateEntity(accountId, chatId, messageId, mediaKey, positionMs, durationMs, completed, source, playerId, updatedAt, lastPlayedAt)

fun BookmarkEntity.toModel() = Bookmark(id, accountId, chatId, messageId, mediaKey, positionMs, label, createdAt, stale)

fun Bookmark.toEntity() = BookmarkEntity(id, accountId, chatId, messageId, mediaKey, positionMs, label, createdAt, stale)

fun ListEntity.toModel() = VideoList(id, accountId, name, kind, createdAt, updatedAt)

fun DownloadEntity.toModel() = DownloadItem(accountId, chatId, messageId, fileId, mediaKey, state, bytes, total, error, createdAt, updatedAt)

fun DownloadItem.toEntity() = DownloadEntity(accountId, chatId, messageId, fileId, mediaKey, state, bytes, total, error, createdAt, updatedAt)
