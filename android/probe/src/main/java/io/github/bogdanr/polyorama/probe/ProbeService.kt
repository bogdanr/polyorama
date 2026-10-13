package io.github.bogdanr.polyorama.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock

/** Foreground service: keeps the process (and the HTTP endpoint) alive, also while asleep. */
class ProbeService : Service() {
    companion object {
        const val PORT = 8300
        private const val CHANNEL = "probe"

        /** ms since boot when the service started in this process; -1 if not yet. */
        @Volatile
        var startedAtElapsed = -1L

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, ProbeService::class.java))
        }
    }

    private var server: HttpServer? = null

    override fun onCreate() {
        super.onCreate()
        startedAtElapsed = SystemClock.elapsedRealtime()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "HY300 probe", NotificationManager.IMPORTANCE_LOW),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("HY300 probe")
            .setContentText("HTTP on port $PORT")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build()
        startForeground(1, notification)
        Probes.log("service started at $startedAtElapsed ms since boot")
        server = HttpServer(applicationContext, PORT).also { it.start() }
        watchdog = AgentWatchdog(applicationContext).also { it.start() }
        KinectLab.start(applicationContext)
    }

    private var watchdog: AgentWatchdog? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        watchdog?.stop()
        server?.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
