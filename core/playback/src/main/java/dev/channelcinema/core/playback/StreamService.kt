package dev.channelcinema.core.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import dev.channelcinema.core.model.EndReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Foreground service (mediaPlayback) that keeps external streams alive while a player holds them. */
class StreamService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var monitorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Holder.coordinator?.stopAll()
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tgplayer:stream")
                .also { it.acquire() }
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tgplayer:stream")
                .also { it.acquire(90 * 60 * 1000L) } // 90-minute safety cap
        }
        startForeground(NOTIF_ID, build("Starting stream", ""), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                while (isActive) {
                    val c = Holder.coordinator
                    val active = c?.sessions?.active?.value.orEmpty().filter { it.primary }
                    if (active.isEmpty()) {
                        delay(2000)
                        if (Holder.coordinator?.sessions?.active?.value.orEmpty().none { it.primary }) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@launch
                        }
                    } else {
                        val s = active.first()
                        val snap = c!!.sessions.primaries().firstOrNull()?.snapshot()
                        val ahead = (snap?.prefixAtPlayhead ?: 0L) shr 20
                        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build("Streaming to ${s.playerLabel} \u00B7 ${s.title}", "Buffered $ahead MB ahead"))
                    }
                    delay(1000)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun build(title: String, text: String): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Stop", stop).addAction(0, "Open app", open)
            .setPriority(NotificationCompat.PRIORITY_LOW).build()
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Streaming", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onDestroy() {
        scope.cancel()
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    object Holder {
        @Volatile var coordinator: PlaybackCoordinator? = null
    }

    companion object {
        private const val CHANNEL = "streaming"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "dev.channelcinema.STOP_STREAM"

        fun start(context: Context) {
            androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, StreamService::class.java))
        }
    }
}
