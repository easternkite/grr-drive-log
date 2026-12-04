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
import com.easternkite.grrdrivelog.recording.DiscardReason
import com.easternkite.grrdrivelog.recording.FinishedSession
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
                    postFinishedNotification(app.controller.stopRecording())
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
                    postFinishedNotification(state.lastFinished)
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
        // A finished session reports itself on a second, audible channel: the ongoing notification
        // only disappears, which is why a stop (especially a failed automatic one) went unnoticed.
        val result = NotificationChannel(
            RESULT_CHANNEL_ID,
            "주행 기록 종료 알림",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "주행 기록이 끝나면 저장 결과와 요약을 알려줍니다"
        }
        manager.createNotificationChannel(result)
    }

    /**
     * Posts the end-of-session notification: the saved summary, or why the session was dropped.
     *
     * It uses its own id, so it survives the foreground notification disappearing and stays in the
     * shade until the driver reads it; tapping it opens the app.
     */
    private fun postFinishedNotification(finished: FinishedSession?) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val text = when {
            finished == null -> "기록이 끝났습니다"
            finished.saved -> buildString {
                append("저장됨 · ")
                append(formatDuration(finished.stats.durationMillis))
                append(" · ")
                append(formatDistance(finished.stats.distanceMeters))
                append(" · ${finished.stats.sampleCount}개 지점")
            }

            finished.discardReason == DiscardReason.TOO_LITTLE_MOVEMENT -> "이동이 없어 저장하지 않았습니다"
            finished.discardReason == DiscardReason.TOO_SHORT -> "너무 짧아 저장하지 않았습니다"
            else -> "저장하지 않았습니다"
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setContentTitle("주행 기록이 종료되었습니다")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        manager.notify(RESULT_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val CHANNEL_ID = "drive-session"
        private const val RESULT_CHANNEL_ID = "drive-session-result"
        private const val NOTIFICATION_ID = 4021
        private const val RESULT_NOTIFICATION_ID = 4022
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
