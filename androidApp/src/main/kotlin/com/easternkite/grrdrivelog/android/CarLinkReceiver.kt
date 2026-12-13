package com.easternkite.grrdrivelog.android

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.easternkite.grrdrivelog.recording.ClassicLinkProfile

/**
 * Manifest-declared receiver for car Bluetooth link changes.
 *
 * It exists so the automatic trigger still works when the app is not open: the broadcast creates the
 * process, [GrrApplication] builds the graph, this receiver forwards the observation, and the
 * foreground service keeps the process alive for recording. Android 14 allows that service start
 * because the app received a Bluetooth broadcast that requires `BLUETOOTH_CONNECT`.
 *
 * The profile the broadcast was about travels with the observation. This receiver used to fold
 * `HEADSET` and `A2DP` into one boolean and the source then cleared both profiles on either one of
 * them, so a head unit handing media back to the radio looked like the car leaving and started the
 * two-minute stop countdown; the in-app receiver, which does know the profile, disagreed with it. Both
 * paths now report the same per-profile fact.
 */
class CarLinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? GrrApplication ?: return
        val device: BluetoothDevice?
        val connected: Boolean
        val profile: ClassicLinkProfile?
        when (intent.action) {
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                // Switching Bluetooth off ends every link, so the running session must be told even
                // though no profile disconnect broadcast is guaranteed.
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    app.onSystemBluetoothOff()
                }
                return
            }

            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                // The transport under both profiles came up. It names no profile, which is why it is
                // passed through [GrrApplication.onSystemCarEvent]'s ACL branch rather than being
                // folded into a profile claim — but it is what a head unit whose profile query stays
                // silent still produces, and it is what wakes the app for that drive.
                device = intent.device()
                connected = true
                profile = null
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                // The ACL link is the transport under both profiles: if it drops, the car is gone.
                device = intent.device()
                connected = false
                profile = null
            }

            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                connected = when (state) {
                    BluetoothProfile.STATE_CONNECTED -> true
                    BluetoothProfile.STATE_DISCONNECTED -> false
                    else -> return
                }
                device = intent.device()
                profile = if (intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) {
                    ClassicLinkProfile.HEADSET
                } else {
                    ClassicLinkProfile.A2DP
                }
            }

            else -> return
        }
        val forTheSelectedCar = app.onSystemCarEvent(
            connected = connected,
            deviceName = device?.safeName(context),
            deviceAddress = device?.address,
            profile = profile,
        )
        // Any paired device can wake this receiver (a headset, a speaker, the OBD adapter). Only the
        // car the user picked may bring up the recording service: a start for anything else was a
        // foreground service and a notification for a car that is not there.
        if (!forTheSelectedCar) return
        if (connected) {
            DriveSessionService.startFromCarLink(context)
        } else {
            DriveSessionService.notifyCarDisconnected(context)
        }
    }

    private fun Intent.device(): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun BluetoothDevice.safeName(context: Context): String? {
        val canRead = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        return if (canRead) runCatching { name }.getOrNull() else null
    }
}
