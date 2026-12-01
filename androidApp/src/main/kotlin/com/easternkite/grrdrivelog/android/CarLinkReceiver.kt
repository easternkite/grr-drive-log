package com.easternkite.grrdrivelog.android

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Manifest-declared receiver for car Bluetooth link changes.
 *
 * It exists so the automatic trigger still works when the app is not open: the broadcast creates the
 * process, [GrrApplication] builds the graph, this receiver forwards the observation, and the
 * foreground service keeps the process alive for recording. Android 14 allows that service start
 * because the app received a Bluetooth broadcast that requires `BLUETOOTH_CONNECT`.
 */
class CarLinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
        val connected = when (state) {
            BluetoothProfile.STATE_CONNECTED -> true
            BluetoothProfile.STATE_DISCONNECTED -> false
            else -> return
        }
        val app = context.applicationContext as? GrrApplication ?: return
        val device = intent.device()
        app.onSystemCarEvent(connected = connected, deviceName = device?.safeName(context), deviceAddress = device?.address)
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
