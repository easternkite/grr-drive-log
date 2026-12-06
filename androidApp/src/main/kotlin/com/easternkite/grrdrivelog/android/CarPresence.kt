package com.easternkite.grrdrivelog.android

import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import java.util.regex.Pattern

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
     * Shows the system's device chooser for the car and associates the picked device.
     *
     * The request carries a [BluetoothDeviceFilter] built from [deviceAddress] (or [deviceName])
     * because a filterless request makes the platform's chooser list every Bluetooth device, and
     * `setSingleDevice(true)` turns a single match into the OS confirmation dialog straight away.
     *
     * [onChooser] receives the chooser's `IntentSender`, which the calling activity must start; its
     * result comes back through [associationFromResult]. [onAssociated] is the other outcome: the
     * platform can create the association without any UI (it was approved before), and it reports
     * that through `onAssociationCreated` instead of a chooser.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun requestAssociation(
        context: Context,
        deviceAddress: String?,
        deviceName: String?,
        onChooser: (IntentSender) -> Unit,
        onAssociated: (String?) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val manager = manager(context) ?: run {
            onFailure("이 Android 버전에서는 기기 연결 관찰을 지원하지 않습니다")
            return
        }
        val request = associationRequest(deviceAddress, deviceName)
        val callback = associationCallback(onChooser, onAssociated, onFailure)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // The Executor overload exists since API 33, which is also where the deprecated
                // Handler one is replaced; both run the callbacks on the main thread here.
                val mainExecutor = Executor { command -> Handler(Looper.getMainLooper()).post(command) }
                manager.associate(request, mainExecutor, callback)
            } else {
                associateOnLegacyPlatform(manager, request, callback)
            }
        }.onFailure { error ->
            Log.w(TAG, "association request failed", error)
            onFailure(describeThrowable(error))
        }
    }

    /** The pre-33 form of [CompanionDeviceManager.associate], which takes a `Handler`. */
    @Suppress("DEPRECATION")
    private fun associateOnLegacyPlatform(
        manager: CompanionDeviceManager,
        request: AssociationRequest,
        callback: CompanionDeviceManager.Callback,
    ) {
        manager.associate(request, callback, Handler(Looper.getMainLooper()))
    }

    /**
     * The request the platform needs: one device, narrowed to the chosen car.
     *
     * `BluetoothDeviceFilter` (not `BluetoothLeDeviceFilter`) because a car head unit is a Classic
     * Bluetooth device; a BLE-only filter would find nothing and the chooser would stay empty.
     */
    private fun associationRequest(deviceAddress: String?, deviceName: String?): AssociationRequest =
        AssociationRequest.Builder()
            .setSingleDevice(true)
            .addDeviceFilter(bluetoothFilter(carDeviceFilterSpec(deviceAddress, deviceName)))
            .build()

    private fun bluetoothFilter(spec: CarDeviceFilterSpec): BluetoothDeviceFilter =
        when (spec) {
            is CarDeviceFilterSpec.Address ->
                BluetoothDeviceFilter.Builder().setAddress(spec.mac).build()

            is CarDeviceFilterSpec.NamePattern ->
                BluetoothDeviceFilter.Builder()
                    .setNamePattern(Pattern.compile(Pattern.quote(spec.name)))
                    .build()

            CarDeviceFilterSpec.AnyBluetooth ->
                BluetoothDeviceFilter.Builder().build()
        }

    /**
     * Watches for the platform's answer to [associate].
     *
     * API 33 renamed `onDeviceFound` to `onAssociationPending` and added `onAssociationCreated`;
     * the deprecated method still bridges to the new name in the platform class, but the callbacks
     * are subclassed explicitly for each API level so that a phone below 33 never loads a class
     * whose parameter types do not exist there.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun associationCallback(
        onChooser: (IntentSender) -> Unit,
        onAssociated: (String?) -> Unit,
        onFailure: (String) -> Unit,
    ): CompanionDeviceManager.Callback =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AssociationCallback33(onChooser, onAssociated, onFailure)
        } else {
            AssociationCallbackLegacy(onChooser, onFailure)
        }

    /** The MAC address the chooser associated, read from the activity result. */
    fun associationFromResult(context: Context, intent: Intent?): String? {
        if (intent == null) return null
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val association = intent.getParcelableExtra(
                CompanionDeviceManager.EXTRA_ASSOCIATION,
                AssociationInfo::class.java,
            )
            association?.deviceMacAddress?.toString() ?: legacyDeviceAddress(intent)
        } else {
            legacyDeviceAddress(intent)
        }
        return address?.uppercase()
    }

    /** The API 33+ result carries [AssociationInfo]; some callers still get the device itself. */
    @Suppress("DEPRECATION")
    private fun legacyDeviceAddress(intent: Intent): String? =
        (intent.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE) as? BluetoothDevice)?.address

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

    /** Korean text for a throw from `associate`, whose own messages are English and cryptic. */
    internal fun describeThrowable(error: Throwable): String = when {
        error.message?.contains("uses-feature", ignoreCase = true) == true ->
            "앱이 Android에 기기 연결 기능을 선언하지 않아 거부되었습니다. 앱을 업데이트한 뒤 다시 시도해 주세요"

        error is SecurityException ->
            "기기 연결이 허용되지 않았습니다. 블루투스 권한을 허용한 뒤 다시 시도해 주세요"

        error is IllegalStateException || error is IllegalArgumentException ->
            "기기 연결 요청을 Android가 거부했습니다(${error.message ?: "원인 미상"})"

        else -> "기기 연결에 실패했습니다(${error.message ?: "원인 미상"})"
    }

    /** Korean text for a failure the platform reported, with its error code when it sent one. */
    internal fun describeFailure(errorCode: Int?, error: CharSequence?): String = when (errorCode) {
        CompanionDeviceManager.RESULT_CANCELED -> "기기 연결을 취소했습니다"
        CompanionDeviceManager.RESULT_USER_REJECTED -> "기기 연결을 거부했습니다"
        CompanionDeviceManager.RESULT_DISCOVERY_TIMEOUT ->
            "차량 기기를 찾지 못했습니다. 시동을 켠 채로 다시 시도해 주세요"
        CompanionDeviceManager.RESULT_INTERNAL_ERROR -> "기기 연결 중 오류가 발생했습니다"
        else -> error?.toString()?.takeIf { it.isNotBlank() } ?: "기기 연결에 실패했습니다"
    }
}

/** The callback shape of API 33+, which is where `onAssociationPending`/`onAssociationCreated` exist. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class AssociationCallback33(
    onChooser: (IntentSender) -> Unit,
    private val onAssociated: (String?) -> Unit,
    onFailure: (String) -> Unit,
) : CarAssociationCallback(onChooser, onFailure) {
    override fun onAssociationCreated(associationInfo: AssociationInfo) {
        Log.i("CarPresence", "association created without a chooser: ${associationInfo.deviceMacAddress}")
        onAssociated(associationInfo.deviceMacAddress?.toString())
    }
}

/** The callback shape of API 31–32, where only the deprecated `onDeviceFound` existed. */
@RequiresApi(Build.VERSION_CODES.S)
private class AssociationCallbackLegacy(
    onChooser: (IntentSender) -> Unit,
    onFailure: (String) -> Unit,
) : CarAssociationCallback(onChooser, onFailure)

/**
 * The shared half of both callbacks.
 *
 * The platform calls exactly one of [onDeviceFound] / [onAssociationPending] for the chooser (the
 * base class bridges the new name to the old one, so overriding both here still launches a single
 * chooser), and it calls both `onFailure` overloads when the association fails — the code-carrying
 * one is only logged so the driver sees one message.
 */
@RequiresApi(Build.VERSION_CODES.S)
private abstract class CarAssociationCallback(
    private val onChooser: (IntentSender) -> Unit,
    private val onFailure: (String) -> Unit,
) : CompanionDeviceManager.Callback() {

    /** The code the platform sent before the message-only callback; null when it sent none. */
    private var lastErrorCode: Int? = null

    override fun onDeviceFound(chooserLauncher: IntentSender) {
        onChooser(chooserLauncher)
    }

    override fun onAssociationPending(intentSender: IntentSender) {
        onChooser(intentSender)
    }

    override fun onFailure(error: CharSequence?) {
        Log.w("CarPresence", "association failed: code=$lastErrorCode message=$error")
        onFailure(CarPresence.describeFailure(lastErrorCode, error))
    }

    override fun onFailure(errorCode: Int, error: CharSequence?) {
        lastErrorCode = errorCode
    }
}
