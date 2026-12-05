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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.home.formatDistance
import com.easternkite.grrdrivelog.home.formatDuration
import com.easternkite.grrdrivelog.recording.DiscardReason
import com.easternkite.grrdrivelog.recording.FinishedSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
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
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "drive session service task failed", error)
        },
    )
    private lateinit var app: GrrApplication
    private var observer: Job? = null
    private var wasRecording = false

    override fun onCreate() {
        super.onCreate()
        app = application as GrrApplication
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android refuses a `location` foreground service started from the background when the app
        // has no "always" location grant (SecurityException) or when the start is not allowed
        // (ForegroundServiceStartNotAllowedException, an IllegalStateException). Crashing here would
        // kill a process that only woke up for a Bluetooth broadcast, so the service gives up
        // quietly and tells the driver what to change instead.
        if (!startForegroundSafely()) {
            postAutomaticRecordingBlockedNotice()
            stopSelf()
            return START_NOT_STICKY
        }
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

    /** Returns false when the platform refused the foreground start; the caller then stops the service. */
    private fun startForegroundSafely(): Boolean = try {
        startForeground(NOTIFICATION_ID, buildNotification())
        true
    } catch (error: SecurityException) {
        Log.w(TAG, "foreground start refused: location permission", error)
        false
    } catch (error: IllegalStateException) {
        Log.w(TAG, "foreground start not allowed", error)
        false
    } catch (error: RuntimeException) {
        Log.w(TAG, "foreground start failed", error)
        false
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
                    runCatching {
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
                    }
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
        val manager = getSystemService(NotificationManager::class.java) ?: return
        createChannels(manager)
    }

    /** Tells the driver why an automatic session could not start; never throws. */
    private fun postAutomaticRecordingBlockedNotice() = postBlockedNotice(this)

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
        private const val TAG = "DriveSessionService"
        private const val BLOCKED_NOTIFICATION_ID = 4023
        private const val CHANNEL_ID = "drive-session"
        private const val RESULT_CHANNEL_ID = "drive-session-result"
        private const val NOTIFICATION_ID = 4021
        private const val RESULT_NOTIFICATION_ID = 4022
        private const val ACTION_STOP = "com.easternkite.grrdrivelog.STOP"
        private const val ACTION_TOGGLE = "com.easternkite.grrdrivelog.TOGGLE"
        private const val ACTION_CAR_LINK = "com.easternkite.grrdrivelog.CAR_LINK"
        private const val ACTION_CAR_UNLINK = "com.easternkite.grrdrivelog.CAR_UNLINK"

        /** Creates the ongoing and result channels; safe to call more than once. */
        private fun createChannels(manager: NotificationManager) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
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

        /** Starts the service from the shared app shell (button press). */
        fun start(context: Context) {
            val started = runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DriveSessionService::class.java).setAction(ACTION_CAR_LINK),
                )
            }
            if (started.isFailure) {
                Log.w(TAG, "foreground service start refused", started.exceptionOrNull())
                postBlockedNotice(context)
            }
        }

        /** Starts the service from the Bluetooth broadcast that woke the process. */
        fun startFromCarLink(context: Context) {
            start(context)
        }

        /**
         * Posts the "set location to always allowed" notice from a context without a running
         * service. `POST_NOTIFICATIONS` may be denied; the call then does nothing.
         */
        fun postBlockedNotice(context: Context) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                createChannels(manager)
                manager.notify(BLOCKED_NOTIFICATION_ID, blockedNoticeNotification(context))
            }.onFailure { error -> Log.w(TAG, "blocked notice not posted", error) }
        }

        private fun blockedNoticeNotification(context: Context): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = "자동 기록을 위해 위치 권한을 '항상 허용'으로 설정해 주세요"
            return NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
                .setContentTitle("자동 기록을 시작하지 못했습니다")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
        }

        /** Tells a running service (if any) that the car link dropped; the controller applies the grace period. */
        fun notifyCarDisconnected(context: Context) {
            // Nothing to start: if the process is alive the controller already received the
            // observation through the manifest receiver, and if it is not alive no session exists.
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, DriveSessionService::class.java).setAction(ACTION_STOP))
            }.onFailure { error -> Log.w(TAG, "stop request refused", error) }
        }
    }
}
