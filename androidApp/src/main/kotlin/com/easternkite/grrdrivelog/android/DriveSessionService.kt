package com.easternkite.grrdrivelog.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.home.formatDistance
import com.easternkite.grrdrivelog.home.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a drive recording while the screen is off.
 *
 * The service owns no recording logic: [GrrApplication.controller] does. The service exists to hold
 * the `location` foreground-service type Android requires for background GPS, to show the ongoing
 * notification with a stop action, and to shut down when the controller reports the session ended.
 */
class DriveSessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: GrrApplication
    private var observer: Job? = null
    private var wasRecording = false

    override fun onCreate() {
        super.onCreate()
        app = application as GrrApplication
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    app.controller.stopRecording()
                    stopSelf()
                }
            }

            ACTION_TOGGLE -> Unit
        }
        observeSession()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observer?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun observeSession() {
        if (observer != null) return
        observer = scope.launch {
            launch {
                // A broadcast can start the service when the automatic trigger is off, or when the
                // car link event never becomes a session. Do not linger as a foreground service.
                kotlinx.coroutines.delay(20_000L)
                if (!app.controller.state.value.recorder.isRecording) stopSelf()
            }
            app.controller.state.collect { state ->
                val recording = state.recorder.isRecording
                if (recording) {
                    wasRecording = true
                    val session = state.recorder.session
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(
                        NOTIFICATION_ID,
                        buildNotification(
                            title = "주행 기록 중",
                            text = buildString {
                                append(formatDuration(session?.durationMillis ?: 0L))
                                append(" · ")
                                append(formatDistance(session?.distanceMeters ?: 0.0))
                                append(" · ")
                                append("${session?.sampleCount ?: 0}개 지점")
                            },
                        ),
                    )
                } else if (wasRecording) {
                    stopSelf()
                }
            }
        }
    }

    private fun buildNotification(
        title: String = "GRR 주행 기록",
        text: String = "시동과 블루투스 연결을 기다리는 중입니다",
    ): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, DriveSessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "기록 정지", stop)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "주행 기록",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "차량 블루투스 연결 시 주행 기록 상태를 표시합니다"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "drive-session"
        private const val NOTIFICATION_ID = 4021
        private const val ACTION_STOP = "com.easternkite.grrdrivelog.STOP"
        private const val ACTION_TOGGLE = "com.easternkite.grrdrivelog.TOGGLE"
        private const val ACTION_CAR_LINK = "com.easternkite.grrdrivelog.CAR_LINK"
        private const val ACTION_CAR_UNLINK = "com.easternkite.grrdrivelog.CAR_UNLINK"

        /** Starts the service from the shared app shell (button press). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DriveSessionService::class.java).setAction(ACTION_CAR_LINK),
            )
        }

        /** Starts the service from the Bluetooth broadcast that woke the process. */
        fun startFromCarLink(context: Context) {
            start(context)
        }

        /** Tells a running service (if any) that the car link dropped; the controller applies the grace period. */
        fun notifyCarDisconnected(context: Context) {
            // Nothing to start: if the process is alive the controller already received the
            // observation through the manifest receiver, and if it is not alive no session exists.
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DriveSessionService::class.java).setAction(ACTION_STOP))
        }
    }
}
