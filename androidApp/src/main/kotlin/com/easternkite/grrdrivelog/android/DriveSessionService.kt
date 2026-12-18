package com.easternkite.grrdrivelog.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.home.formatDistance
import com.easternkite.grrdrivelog.home.formatDuration
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.DiscardReason
import com.easternkite.grrdrivelog.recording.FinishedSession
import com.easternkite.grrdrivelog.recording.drive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps a drive recording **and the virtual exhaust** alive while the screen is off.
 *
 * The service owns no recording or audio logic: [GrrApplication.controller] drives the recorder and
 * `AndroidExhaustSynth`. The service exists to hold the foreground types Android requires for a
 * background workload — `location` for GPS, `mediaPlayback` while the exhaust note plays so the audio
 * thread is not frozen with the app in the background, and `connectedDevice` while it was started
 * from the car link — to show the ongoing notification with a stop action, and to shut down when
 * neither a session nor the exhaust needs it.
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
    private var startedFromCarLink = false
    /** The current foreground notification already carries the `mediaPlayback` type. */
    private var mediaTypeApplied = false
    /** Held for exactly the length of a session; see [acquireWakeLock]. */
    private var wakeLock: PowerManager.WakeLock? = null
    /** True while the ten-minute wake-up is armed for the session in progress; see [DriveSessionAlarm]. */
    private var wakeAlarmArmed = false

    override fun onCreate() {
        super.onCreate()
        app = application as GrrApplication
        isRunning = true
        createChannel()
        app.diagEvents.record("svc:create", null)
    }

    /**
     * A memory-pressure callback is the one place the app is told the process is a candidate for the
     * system's next kill. It used to be ignored entirely, so a drive that ended under memory pressure
     * had nothing to say for itself; it is a line in the black box now.
     */
    override fun onTrimMemory(level: Int) {
        if (::app.isInitialized) app.diagEvents.record("mem:trim", level.toString())
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        if (::app.isInitialized) app.diagEvents.record("mem:low", null)
        super.onLowMemory()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android refuses a foreground service started from the background when the app has no
        // "always" location grant (SecurityException), when the start is not allowed
        // (ForegroundServiceStartNotAllowedException) or when a declared foreground type's
        // precondition is missing. Crashing here would kill a process that only woke up for a
        // Bluetooth broadcast or a device-presence callback, so the service gives up quietly and
        // tells the driver what to change instead.
        // A car-link start asks for the `connectedDevice` foreground type; a UI start does not. A
        // sticky restart carries no intent, and it must keep the origin of the start it is replacing:
        // downgrading to `location` alone is exactly the case Android 14 refuses in the background.
        when (intent?.action) {
            ACTION_CAR_LINK -> startedFromCarLink = true
            ACTION_START -> startedFromCarLink = false
        }
        app.diagEvents.record("svc:start", "action=${intent?.action ?: "restart"} carLink=$startedFromCarLink")
        if (!startForegroundSafely()) {
            // No host means no start: a request the controller is holding must not be applied, or the
            // session would record with no notification, no wake lock and no foreground slot — the ghost
            // session the 12/12 drive froze in. Dropping it is also what tells the driver the automatic
            // start failed, instead of leaving a log that stops twelve minutes later for no visible reason.
            app.controller.setRecordingHost(false)
            postAutomaticRecordingBlockedNotice()
            stopSelf()
            return START_NOT_STICKY
        }
        // The foreground notification is up, so this service is a host now: a start request that arrived
        // while it was coming up is applied here, in the same order Android delivered it.
        app.controller.setRecordingHost(true)
        if (intent == null) {
            // START_STICKY restart: the system killed this process and brought the service back. Any
            // session it was recording is gone, and its last checkpoint is still open on disk.
            app.appScope.launch {
                runCatching { app.recovery.recover() }
            }
        }
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    // The notification's stop action is the last chance to write the session: run the
                    // close-out uncancellable so a stopSelf() or a cancelled scope cannot cut it short.
                    val finished = withContext(NonCancellable) {
                        app.controller.stopRecording(StopCause.MANUAL)
                    }
                    postFinishedNotification(finished)
                    stopSelf()
                }
            }

            ACTION_TOGGLE -> Unit
        }
        observeSession()
        return START_STICKY
    }

    /**
     * Starts the foreground notification with the types this start needs, falling back to `location`
     * alone when the platform refuses the wider mask.
     *
     * Returns false when every attempt was refused; the caller then stops the service.
     */
    private fun startForegroundSafely(): Boolean {
        val notification = buildNotification()
        val exhaustPlaying = app.controller.state.value.exhaust.playing || mediaTypeApplied
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (exhaustPlaying) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (startedFromCarLink) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (tryStartForeground(notification, types)) {
                mediaTypeApplied = mediaTypeApplied || exhaustPlaying
                app.diagEvents.record("fgs:ok", "types=$types")
                return true
            }
            Log.w(TAG, "foreground types $types refused; retrying with location only")
            app.diagEvents.record("fgs:retry", "types=$types")
        }
        val started = tryStartForeground(notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        app.diagEvents.record(if (started) "fgs:ok" else "fgs:refused", "types=location")
        return started
    }

    private fun tryStartForeground(notification: Notification, types: Int): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (error: SecurityException) {
        Log.w(TAG, "foreground start refused: missing permission or type precondition", error)
        app.diagEvents.record("fgs:security", "types=$types ${error.message}")
        false
    } catch (error: IllegalStateException) {
        Log.w(TAG, "foreground start not allowed", error)
        app.diagEvents.record("fgs:not_allowed", "types=$types ${error.message}")
        false
    } catch (error: RuntimeException) {
        Log.w(TAG, "foreground start failed", error)
        app.diagEvents.record("fgs:failed", "types=$types ${error.message}")
        false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        if (::app.isInitialized) app.diagEvents.record("svc:destroy", "recording=${app.controller.state.value.recorder.isRecording}")
        // The service is going away and with it the only thing that keeps the process foreground: a start
        // request that arrives from here on has to wait for the next host instead of recording unattended.
        if (::app.isInitialized) app.controller.setRecordingHost(false)
        // Without a session there is nothing to wake up for; a leftover alarm would only bring the process
        // back to do nothing.
        DriveSessionAlarm.cancel(applicationContext)
        wakeAlarmArmed = false
        // The system can destroy the service while a session is still open (reclaiming the process's
        // foreground slot, or the task being swiped away). The session is closed on the process scope
        // and uncancellable, because this service scope is cancelled on the next line. The result is
        // posted from here as well: the observer that normally reports it dies with this scope, so a
        // stop this service performs itself used to write a log and tell the driver nothing.
        if (::app.isInitialized && app.controller.state.value.recorder.isRecording) {
            val context = applicationContext
            app.appScope.launch {
                val finished = withContext(NonCancellable) { app.controller.stopRecording(StopCause.SERVICE_DESTROY) }
                if (finished != null) postFinishedNotification(context, finished)
            }
        }
        releaseWakeLock()
        observer?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Keeps the CPU awake for the length of a session.
     *
     * A foreground service is not enough on its own: with the screen off, an OEM power manager can still
     * destroy it, and the 12/09 log ended 11 minutes into a drive with no wake lock held anywhere in the
     * app (`WAKE_LOCK` was not even declared). A partial wake lock does not keep the screen on — it only
     * keeps the process from being frozen between GPS fixes. The timeout bounds a leaked lock to one long
     * drive rather than to the rest of the day.
     */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        val lock = runCatching {
            power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
            }
        }.getOrNull() ?: return
        val acquired = runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MILLIS) }.isSuccess
        if (!acquired) {
            Log.w(TAG, "partial wake lock refused; check the WAKE_LOCK permission")
            if (::app.isInitialized) app.diagEvents.record("wake:refused", null)
            return
        }
        wakeLock = lock
        if (::app.isInitialized) app.diagEvents.record("wake:ok", null)
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        wakeLock = null
        runCatching { if (lock.isHeld) lock.release() }
    }

    private fun observeSession() {
        if (observer != null) return
        observer = scope.launch {
            launch { stopWhenIdle() }
            app.controller.state.collect { state ->
                // One derivation for both surfaces: the shade and the home screen render the same
                // [DriveStatus], so `주행 기록 중` in the notification and `연결 확인 중` on the card
                // can no longer be two halves of the same moment (2026-12-13 14:58).
                val status = state.drive
                val recording = status.isRecording
                val exhaustPlaying = state.exhaust.playing
                if (recording) {
                    wasRecording = true
                    acquireWakeLock()
                    // One alarm per session, armed on the transition rather than on every state change: the
                    // state moves with every fix (~1 Hz), and re-arming there would push the wake-up out
                    // forever. [DriveSessionWakeReceiver] re-arms it when it fires.
                    if (!wakeAlarmArmed) {
                        DriveSessionAlarm.schedule(applicationContext)
                        wakeAlarmArmed = true
                        app.diagEvents.record("alarm:armed", null)
                    }
                    val session = state.recorder.session
                    val manager = getSystemService(NotificationManager::class.java)
                    // The first line is the state word the app shows; the second carries the numbers and,
                    // when the car is not confirmed, the same note the home card shows under them.
                    val text = buildString {
                        append(if (state.recorder.gpsState == com.easternkite.grrdrivelog.recording.GpsState.LIVE) "GPS 정상" else "GPS 대기")
                        if (state.settings.obdTelemetryEnabled) {
                            append(if (state.obd.isConnected) " · OBD 연결" else " · OBD 미연결")
                        }
                        append(" · ")
                        append(formatDistance(session?.distanceMeters ?: 0.0))
                        append(" · ")
                        append("${session?.sampleCount ?: 0}개 지점")
                        status.detail?.let { note ->
                            append(" · ")
                            append(note)
                        }
                    }
                    runCatching {
                        manager?.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                title = if (state.recorder.lastSaveFailure != null) "저장 실패 · 재시도 중" else status.headline,
                                text = text,
                                startedAt = session?.startedAtMillis,
                            ),
                        )
                    }
                } else if (wasRecording) {
                    postFinishedNotification(state.recorder.finished)
                    wasRecording = false
                    DriveSessionAlarm.cancel(applicationContext)
                    wakeAlarmArmed = false
                    releaseWakeLock()
                    if (!exhaustPlaying) {
                        stopSelf()
                        // Do not post a waiting notification while Android tears down the host.
                        return@collect
                    }
                } else if (exhaustPlaying) {
                    // The exhaust started after the service did (the recording ended, or the user
                    // turned the sound on): re-announce the foreground with the mediaPlayback type so
                    // the audio thread is not frozen with the app in the background.
                    if (!mediaTypeApplied) startForegroundSafely()
                    // Keep the audio thread out of the cached-app freezer while the note plays.
                    runCatching {
                        getSystemService(NotificationManager::class.java)?.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                title = "가상 배기음 재생 중",
                                text = "화면이 꺼져도 RPM을 따라 계속 재생합니다",
                            ),
                        )
                    }
                } else {
                    // The service is up and waiting for the car (a presence callback started it but the
                    // link is not confirmed yet, or the driver opened the app). The shade says exactly
                    // what the screen says it is waiting for.
                    val manager = getSystemService(NotificationManager::class.java)
                    runCatching {
                        manager?.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                title = status.headline,
                                text = status.detail ?: WAITING_DEFAULT_TEXT,
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * Shuts the service down once nothing needs it: no session and no exhaust note for 20 s.
     *
     * The virtual exhaust keeps the service up while it is enabled and the car is linked, because
     * that is exactly the screen-off case where Android would otherwise freeze the audio thread.
     */
    private suspend fun stopWhenIdle() {
        var idleChecks = 0
        while (true) {
            kotlinx.coroutines.delay(IDLE_CHECK_MILLIS)
            val state = app.controller.state.value
            val needed = state.recorder.isRecording || state.exhaust.playing ||
                (state.exhaust.enabled && state.carLink.status == CarLinkStatus.CONNECTED)
            idleChecks = if (needed) 0 else idleChecks + 1
            if (idleChecks >= IDLE_CHECKS_BEFORE_STOP) {
                app.diagEvents.record("svc:idle_stop", null)
                stopSelf()
                return
            }
        }
    }

    private fun buildNotification(
        title: String = "GRR 주행 기록",
        text: String = WAITING_DEFAULT_TEXT,
        startedAt: Long? = null,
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
            .apply {
                if (startedAt != null) {
                    setWhen(startedAt)
                    setUsesChronometer(true)
                    setRequestPromotedOngoing(true)
                }
            }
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
    private fun postFinishedNotification(finished: FinishedSession?) = postFinishedNotification(this, finished)

    private fun postFinishedNotification(context: Context, finished: FinishedSession?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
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
            else -> "주행 기록 저장 실패 · 저장 공간을 확인하세요"
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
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
        private const val ACTION_START = "com.easternkite.grrdrivelog.START"

        /**
         * The start that came from the car link (a Bluetooth broadcast or a presence callback).
         *
         * It is what selects `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` in [startForegroundSafely].
         * The constant existed but nothing ever sent it: [startFromCarLink] called [start], which
         * sends [ACTION_START], so the declared foreground type was never requested and Android 14+
         * refused the background start — the process was then killed one to two minutes in.
         */
        private const val ACTION_CAR_LINK = "com.easternkite.grrdrivelog.CAR_LINK"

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

        /** True while the service holds a foreground notification. */
        @Volatile
        var isRunning: Boolean = false
            private set

        /** 5 s steps of the idle shutdown check. */
        private const val IDLE_CHECK_MILLIS: Long = 5_000L

        /** Tag that names the holder in `dumpsys power`. */
        private const val WAKE_LOCK_TAG: String = "grr:drive"

        /** Bound on a leaked partial wake lock: longer than any single drive, shorter than a day. */
        private const val WAKE_LOCK_TIMEOUT_MILLIS: Long = 6L * 60L * 60L * 1_000L

        /** Four idle steps (~20 s) without a session or an exhaust note end the service. */
        private const val IDLE_CHECKS_BEFORE_STOP: Int = 4

        /** What the shade says when the app is up and waiting, and the status has no line of its own. */
        private const val WAITING_DEFAULT_TEXT: String = "시동과 블루투스 연결을 기다리는 중입니다"

        /** Starts the service from the shared app shell (button press or the exhaust toggle). */
        fun start(context: Context) {
            requestStart(context, ACTION_START)
        }

        /** Starts the service from the Bluetooth broadcast or the presence callback that woke the process. */
        fun startFromCarLink(context: Context) {
            requestStart(context, ACTION_CAR_LINK)
        }

        private fun requestStart(context: Context, action: String) {
            val started = runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DriveSessionService::class.java).setAction(action),
                )
            }
            if (started.isFailure) {
                Log.w(TAG, "foreground service start refused", started.exceptionOrNull())
                postBlockedNotice(context)
            }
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
