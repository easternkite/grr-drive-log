package com.easternkite.grrdrivelog.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Receives [DriveSessionAlarm]'s wake-up and puts the recording service back on its feet.
 *
 * Three things can be true when it fires, and each has an answer:
 *
 * 1. **The session is still recording** — the process was never stopped, or the platform let it run. The
 *    alarm only re-arms itself; starting the service again would restart a foreground notification that
 *    is already correct.
 * 2. **The process died with a session open** — this is what the alarm is for. The application has just
 *    run its recovery pass, which closed that log at its last heartbeat and left a resume wish, so the
 *    service is started through the same car-link path a Bluetooth connection uses. If the car is still
 *    linked, the controller starts a `RESUME` segment that continues the drive; if it is not, the service
 *    idles out and the wish waits for the car.
 * 3. **Nothing was recording and nothing was lost** — the alarm is stale (the process that armed it died
 *    after the session ended). It is cancelled rather than re-armed.
 *
 * The re-arm happens first, before any decision: a receiver that cannot get the service up, or a process
 * that dies again inside this callback, still leaves the next window covered.
 */
class DriveSessionWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REARM) return
        val app = context.applicationContext as? GrrApplication ?: return
        DriveSessionAlarm.schedule(context)
        val recording = runCatching { app.controller.state.value.recorder.isRecording }.getOrDefault(true)
        if (recording) return
        val lost = runCatching { app.controller.hasPendingResume }.getOrDefault(true)
        if (!lost) {
            DriveSessionAlarm.cancel(context)
            return
        }
        Log.i(TAG, "wake-up: continuing the session an earlier process left open")
        DriveSessionService.startFromCarLink(context)
    }

    companion object {
        private const val TAG = "DriveSessionWakeReceiver"

        /** The only action this receiver answers; it is a private contract with [DriveSessionAlarm]. */
        const val ACTION_REARM: String = "com.easternkite.grrdrivelog.REARM"
    }
}
