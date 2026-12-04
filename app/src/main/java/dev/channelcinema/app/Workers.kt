package dev.channelcinema.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Applies the stream-cache policy; never touches offline downloads or files of active sessions. */
class JanitorWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as App).graph
        if (graph.accountId.value == 0L) return Result.retry()
        return runCatching { graph.playback.runCacheJanitor() }.fold({ Result.success() }, { Result.retry() })
    }
}

fun scheduleJanitor(context: Context) {
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "cache-janitor", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<JanitorWorker>(6, TimeUnit.HOURS).build(),
    )
}
