package com.easternkite.grrdrivelog.android

import android.companion.AssociationRequest
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * The OS-level association that lets Android wake this app in the background for the car.
 *
 * A `CompanionDeviceManager` association is what turns "the car's Bluetooth appeared or went away"
 * into a callback the platform delivers even when the app is not running — the mechanism a car
 * insurance app uses. The manifest Bluetooth receiver stays as the second path, and this file is
 * written so that a phone below API 31 (where observing device presence does not exist) simply
 * reports the feature as unsupported.
 */
object CarPresence {
    private const val TAG: String = "CarPresence"

    /** True on API 31+, where [CompanionDeviceManager.startObservingDevicePresence] exists. */
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun manager(context: Context): CompanionDeviceManager? =
        if (isSupported) {
            context.getSystemService(CompanionDeviceManager::class.java)
        } else {
            null
        }

    /** Addresses the app is already associated with, or an empty list when unsupported. */
    fun associatedAddresses(context: Context): List<String> {
        val manager = manager(context) ?: return emptyList()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.myAssociations.mapNotNull { association ->
                    association.deviceMacAddress?.toString()
                }
            } else {
                @Suppress("DEPRECATION")
                manager.associations
            }
        }.onFailure { error -> Log.w(TAG, "reading associations failed", error) }
            .getOrDefault(emptyList())
            .filterNotNull()
            .map { it.uppercase() }
    }

    fun isAssociated(context: Context, deviceAddress: String?): Boolean {
        val address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return associatedAddresses(context).any { it.equals(address, ignoreCase = true) }
    }

    /**
     * Shows the system's device chooser and associates the picked device.
     *
     * [launch] receives the chooser's `IntentSender`, which the calling activity must start; its
     * result comes back through [associationFromResult].
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun requestAssociation(
        context: Context,
        onChooser: (IntentSender) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val manager = manager(context) ?: run {
            onFailure("이 Android 버전에서는 기기 연결 관찰을 지원하지 않습니다")
            return
        }
        val request = AssociationRequest.Builder()
            .setSingleDevice(true)
            .build()
        runCatching {
            // The Handler overload exists since API 26; the Executor one only since 33.
            manager.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        onChooser(chooserLauncher)
                    }

                    override fun onFailure(error: CharSequence?) {
                        onFailure(error?.toString() ?: "기기 연결에 실패했습니다")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }.onFailure { error ->
            Log.w(TAG, "association request failed", error)
            onFailure(error.message ?: "기기 연결에 실패했습니다")
        }
    }

    /** The MAC address the chooser associated, read from the activity result. */
    fun associationFromResult(context: Context, intent: Intent?): String? {
        if (intent == null) return null
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, android.companion.AssociationInfo::class.java)
                ?.deviceMacAddress?.toString()
        } else {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE) as? android.bluetooth.BluetoothDevice)
                ?.address
        }
        return address?.uppercase()
    }

    /**
     * Asks the platform to call [CarCompanionService] when [deviceAddress] appears or disappears.
     *
     * Returns `null` on success, or a short Korean message explaining why the platform refused.
     */
    fun startObserving(context: Context, deviceAddress: String?): String? {
        val address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?: return "차량 블루투스 기기를 먼저 선택하세요"
        if (!isSupported) return "이 Android 버전에서는 기기 연결 관찰을 지원하지 않습니다"
        val manager = manager(context) ?: return "기기 연결 서비스를 사용할 수 없습니다"
        return runCatching {
            manager.startObservingDevicePresence(address)
            null
        }.getOrElse { error ->
            Log.w(TAG, "observing $address failed", error)
            when (error) {
                is SecurityException -> "기기 연결을 허용해야 백그라운드 자동 기록이 동작합니다"
                else -> error.message ?: "기기 연결을 허용해야 백그라운드 자동 기록이 동작합니다"
            }
        }
    }

    /** Stops the presence subscription, e.g. when the user picks a different car. */
    fun stopObserving(context: Context, deviceAddress: String?) {
        val address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (!isSupported) return
        val manager = manager(context) ?: return
        runCatching { manager.stopObservingDevicePresence(address) }
            .onFailure { error -> Log.w(TAG, "stop observing $address failed", error) }
    }
}
