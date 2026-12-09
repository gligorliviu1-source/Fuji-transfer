package dev.fujitransfer.app.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.fujitransfer.app.FujiTransferApplication
import dev.fujitransfer.app.MainActivity
import dev.fujitransfer.data.ConnectionState
import dev.fujitransfer.data.db.TransferJobStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class FujiTransferForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as FujiTransferApplication).container
        when (intent?.action) {
            ACTION_PAUSE -> container.repository.pauseQueue()
            ACTION_CANCEL_ALL -> container.repository.cancelAllJobs()
        }

        ensureChannel()
        val initial = buildNotification("Camera link active", 0, 0)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    initial,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, initial)
            }
        } catch (e: ForegroundServiceStartNotAllowedException) {
            container.diagnostics.log("fgs_start_blocked", category = "service", detail = e.message ?: "")
            stopSelf()
            return START_NOT_STICKY
        } catch (se: SecurityException) {
            container.diagnostics.log("fgs_security_err", category = "service", detail = se.message ?: "")
            stopSelf()
            return START_NOT_STICKY
        }

        if (observerJob == null) {
            observerJob = serviceScope.launch {
                val nm = getSystemService(NotificationManager::class.java)
                combine(
                    container.repository.connectionState,
                    container.repository.transferJobs,
                ) { conn, jobs ->
                    val active = jobs.filter {
                        it.status == TransferJobStatus.QUEUED.name || it.status == TransferJobStatus.IN_PROGRESS.name
                    }
                    conn to active
                }.collect { (conn, active) ->
                    if (conn is ConnectionState.Disconnected && active.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@collect
                    }
                    val current = active.firstOrNull()
                    val title = when {
                        current != null -> "Importing ${current.filename} (${active.size} remaining)"
                        conn is ConnectionState.Ready -> "Connected to ${conn.cameraName}"
                        conn is ConnectionState.Connecting -> "Connecting to camera..."
                        else -> "Camera session active"
                    }
                    val progressPct = if (current != null && current.expectedBytes > 0L) {
                        ((current.bytesWritten * 100L) / current.expectedBytes).toInt().coerceIn(0, 100)
                    } else 0
                    val canNotify = Build.VERSION.SDK_INT < 33 ||
                        ContextCompat.checkSelfPermission(
                            this@FujiTransferForegroundService,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                    if (canNotify) {
                        nm?.notify(NOTIFICATION_ID, buildNotification(title, progressPct, active.size))
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Camera Transfers",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun buildNotification(text: String, progressPct: Int, activeCount: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FujiTransferForegroundService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FujiTransferForegroundService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("FujiTransfer")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .apply {
                if (activeCount > 0) {
                    setProgress(100, progressPct, false)
                    addAction(0, "Pause", pauseIntent)
                    addAction(0, "Cancel All", cancelIntent)
                }
            }
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "fuji_transfer_session"
        const val NOTIFICATION_ID = 4012
        const val ACTION_PAUSE = "dev.fujitransfer.app.PAUSE_QUEUE"
        const val ACTION_CANCEL_ALL = "dev.fujitransfer.app.CANCEL_QUEUE"

        fun ensureStarted(context: Context) {
            val intent = Intent(context, FujiTransferForegroundService::class.java)
            runCatching { context.startForegroundService(intent) }
        }
    }
}
