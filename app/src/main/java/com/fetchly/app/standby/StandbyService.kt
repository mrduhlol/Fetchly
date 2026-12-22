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
import android.os.Build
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the Fetchly process and its in-process Chaquopy/yt-dlp engine warm in
 * RAM so Share -> Fetchly responds immediately without a cold start.
 *
 * Controlled by [FetchlyTileService] and automatically shuts down after
 * [IDLE_TIMEOUT_MS] of inactivity (reset whenever a share arrives).
 */
class StandbyService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var idleJob: Job? = null
    private var lastStartId: Int = 0
    private var timerGeneration: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                stopStandby(startId)
                return START_NOT_STICKY
            }
            ACTION_TOUCH -> {
                if (_isActive.value) resetIdleTimer()
                return START_NOT_STICKY
            }
        }

        ensureChannel(this)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)

        if (!desiredActive.get()) {
            stopStandby(startId)
            return START_NOT_STICKY
        }

        _isActive.value = true
        syncTile()
        resetIdleTimer()

        val graph = (application as FetchlyApp).graph
        scope.launch(Dispatchers.IO) { graph.engine.warmUp() }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopStandby(startId)
    }

    override fun onDestroy() {
        timerGeneration++
        idleJob?.cancel()
        scope.cancel()
        desiredActive.set(false)
        if (_isActive.value) {
            _isActive.value = false
            syncTile()
        }
        super.onDestroy()
    }

    private fun resetIdleTimer() {
        idleJob?.cancel()
        val gen = ++timerGeneration
        val startId = lastStartId
        idleJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (gen == timerGeneration) {
                stopStandby(startId)
            }
        }
    }

    private fun stopStandby(startId: Int = lastStartId) {
        timerGeneration++
        idleJob?.cancel()
        desiredActive.set(false)
        _isActive.value = false
        syncTile()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (startId > 0) {
            stopSelfResult(startId)
        } else {
            stopSelf()
        }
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

        private val desiredActive = AtomicBoolean(false)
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
            desiredActive.set(true)
            val intent = Intent(context, StandbyService::class.java).setAction(ACTION_START)
            val ok = runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
            if (!ok) desiredActive.set(false)
            return ok
        }

        fun stop(context: Context): Boolean {
            desiredActive.set(false)
            if (!_isActive.value) return true
            val intent = Intent(context, StandbyService::class.java).setAction(ACTION_STOP)
            return runCatching { context.startService(intent) }.isSuccess
        }

        /** Resets the idle auto-off timer when the user shares a link while standby is active. */
        fun touch(context: Context) {
            if (!_isActive.value) return
            val intent = Intent(context, StandbyService::class.java).setAction(ACTION_TOUCH)
            runCatching { context.startService(intent) }
        }
    }
}
