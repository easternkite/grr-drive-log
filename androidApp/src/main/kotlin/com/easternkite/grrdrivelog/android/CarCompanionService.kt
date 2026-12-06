package com.easternkite.grrdrivelog.android

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * The `CompanionDeviceService` the OS calls when an associated car Bluetooth device appears.
 *
 * It is declared in the manifest with the `BIND_COMPANION_DEVICE_SERVICE` permission, so the system
 * binds it in this app's process and delivers presence changes without the app running. That is the
 * path that keeps automatic start working on Android 14+, where a Bluetooth broadcast no longer
 * reliably wakes a manifest receiver and a background `startForegroundService()` is refused: the
 * callback itself is the platform's permission to start the recording service.
 */
@RequiresApi(Build.VERSION_CODES.S)
class CarCompanionService : CompanionDeviceService() {
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        handleAppeared(addressOf(associationInfo))
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        handleDisappeared(addressOf(associationInfo))
    }

    /**
     * MAC address of the association.
     *
     * [AssociationInfo.getDeviceMacAddress] only exists from API 33, and the platform calls it only
     * there; on 31–32 the deprecated String callbacks above carry the address instead.
     */
    private fun addressOf(associationInfo: AssociationInfo): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            associationInfo.deviceMacAddress?.toString()
        } else {
            null
        }

    /** API 31–32 delivered the raw address instead of an [AssociationInfo]. */
    @Deprecated("Superseded by onDeviceAppeared(AssociationInfo) on API 33+")
    override fun onDeviceAppeared(deviceAddress: String) {
        handleAppeared(deviceAddress)
    }

    @Deprecated("Superseded by onDeviceDisappeared(AssociationInfo) on API 33+")
    override fun onDeviceDisappeared(deviceAddress: String) {
        handleDisappeared(deviceAddress)
    }

    /** The platform can restart the service after a process death; presence is re-read on bind. */
    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "companion device service created")
    }

    private fun handleAppeared(deviceAddress: String?) {
        Log.i(TAG, "car device appeared: $deviceAddress")
        val app = application as? GrrApplication ?: return
        app.onCompanionDeviceAppeared(deviceAddress)
    }

    private fun handleDisappeared(deviceAddress: String?) {
        Log.i(TAG, "car device disappeared: $deviceAddress")
        val app = application as? GrrApplication ?: return
        app.onCompanionDeviceDisappeared(deviceAddress)
    }

    private companion object {
        const val TAG = "CarCompanionService"
    }
}
