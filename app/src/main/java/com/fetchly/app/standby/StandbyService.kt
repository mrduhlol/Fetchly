package com.fetchly.app.standby

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fetchly.app.FetchlyApp
import com.fetchly.app.MainActivity
import com.fetchly.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Keeps the Fetchly process and its in-process Chaquopy/yt-dlp engine warm in
 * RAM so Share -> Fetchly responds immediately without a cold start.
 *
 * Controlled by [FetchlyTileService] and automatically shuts down after
 * [IDLE_TIMEOUT_MS] of inactivity (reset whenever a share arrives).
 */
class StandbyService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStandby()
                return START_NOT_STICKY
            }
            ACTION_TOUCH -> {
                handleStandbyTouch(_isActive.value, startId, ::resetIdleTimer) { stopSelfResult(it) }
                return START_NOT_STICKY
            }
        }

        val promoted = tryStandbyStart {
            ensureChannel(this)
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
        if (!promoted) {
            stopStandby()
            return START_NOT_STICKY
        }

        _isActive.value = true
        syncTile()
        resetIdleTimer()

        val graph = (application as FetchlyApp).graph
        scope.launch { graph.engine.warmUp() }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopStandby()
    }

    override fun onDestroy() {
        idleJob?.cancel()
        scope.cancel()
        if (_isActive.value) {
            _isActive.value = false
            syncTile()
        }
        super.onDestroy()
    }

    private fun resetIdleTimer() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            stopStandby()
        }
    }

    private fun stopStandby() {
        idleJob?.cancel()
        _isActive.value = false
        syncTile()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun syncTile() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, FetchlyTileService::class.java),
            )
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StandbyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_apollo)
            .setContentTitle(getString(R.string.standby_notification_title))
            .setContentText(getString(R.string.standby_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.standby_action_turn_off), stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "fetchly_standby_v1"
        private const val NOTIFICATION_ID = 4042
        private const val IDLE_TIMEOUT_MS = 60L * 60L * 1000L // 60 minutes

        private const val ACTION_START = "com.fetchly.app.standby.START"
        private const val ACTION_STOP = "com.fetchly.app.standby.STOP"
        private const val ACTION_TOUCH = "com.fetchly.app.standby.TOUCH"

        private val _isActive = MutableStateFlow(false)
        val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notifications_channel_standby),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }

        fun start(context: Context): Boolean {
            val intent = Intent(context, StandbyService::class.java).setAction(ACTION_START)
            return tryStandbyStart { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            if (!_isActive.value) return
            context.stopService(Intent(context, StandbyService::class.java))
        }

        /** Resets the idle auto-off timer when the user shares a link while standby is active. */
        fun touch(context: Context) {
            if (!_isActive.value) return
            val intent = Intent(context, StandbyService::class.java).setAction(ACTION_TOUCH)
            runCatching { context.startService(intent) }
        }
    }
}

/** Also catches ForegroundServiceStartNotAllowedException via its API 29-safe base class. */
internal inline fun tryStandbyStart(start: () -> Unit): Boolean = try {
    start()
    true
} catch (_: IllegalStateException) {
    false
} catch (_: SecurityException) {
    false
}

internal inline fun handleStandbyTouch(active: Boolean, startId: Int, reset: () -> Unit, stop: (Int) -> Unit) {
    if (active) reset() else stop(startId)
}
