package com.easternkite.grrdrivelog.recording

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import run.thespot.weft.bluetooth.BluetoothAdapterState
import run.thespot.weft.bluetooth.BluetoothPlugin
import run.thespot.weft.bluetooth.BluetoothScanFilter

/**
 * Detects a car link from two sources:
 *
 * 1. The classic Bluetooth profiles a head unit uses for calls and media (`HEADSET`, `A2DP`).
 *    Connection-state broadcasts cover every change after startup, and a profile proxy query covers
 *    the case where the app opens while already paired and connected in the car.
 * 2. Weft's BLE central (`weft-bluetooth`) for cars that expose a BLE advertisement (digital key or
 *    wireless projection). A sighting marks the car present; 45 s without one clears it so a car
 *    that parks and powers down still ends the session.
 *
 * Observations are collapsed into one status: the classic link wins, BLE fills the gap, and the
 * source of the last event travels with it for the UI. A missing `BLUETOOTH_CONNECT` grant is not an
 * error here: the source stays `UNKNOWN` and the user can still start manually.
 */
public class AndroidCarLinkSource(
    private val context: Context,
    bluetoothPlugin: BluetoothPlugin?,
    private val scope: CoroutineScope,
    bleNamePrefix: String? = "GRANDEUR",
) : CarLinkSource {
    private val mutableEvents = MutableSharedFlow<CarLinkEvent>(
        replay = 1,
        extraBufferCapacity = 8,
    )
    override val events: SharedFlow<CarLinkEvent> = mutableEvents.asSharedFlow()

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val blePrefix: String? = bleNamePrefix?.takeIf { it.isNotBlank() }
    private val blePlugin: BluetoothPlugin? = bluetoothPlugin

    private var classicConnected: Boolean? = null
    private var classicDeviceName: String? = null
    private var blePresent: Boolean = false
    private var bleDeviceName: String? = null
    private var lastBleSightingMillis: Long = 0L
    private var lastStatus: CarLinkStatus? = null
    private var lastSource: String? = null

    private var receiverRegistered = false
    private var watcherJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                    if (state == BluetoothAdapter.STATE_OFF) {
                        classicConnected = false
                        classicDeviceName = null
                        blePresent = false
                        publish("adapter")
                    }
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = intent.bluetoothDevice() ?: return
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            classicConnected = true
                            classicDeviceName = device.safeName()
                            publish(if (intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) "headset" else "a2dp")
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            classicConnected = false
                            classicDeviceName = null
                            publish("classic")
                        }
                    }
                }
            }
        }
    }

    /**
     * Feeds an observation from a manifest-declared receiver that runs even when no screen is open.
     * The classic state is updated so a later BLE sighting cannot contradict it.
     */
    public fun accept(event: CarLinkEvent) {
        when (event.status) {
            CarLinkStatus.CONNECTED -> {
                classicConnected = true
                classicDeviceName = event.deviceName
            }

            CarLinkStatus.DISCONNECTED -> {
                classicConnected = false
                classicDeviceName = null
            }

            CarLinkStatus.UNKNOWN -> Unit
        }
        publish(event.source ?: "receiver")
    }

    /** Registers the receiver, starts the BLE watch, and emits the current state. */
    public fun start() {
        registerReceiver()
        queryConnectedProfiles()
        startBleWatch()
        watcherJob = scope.launch {
            while (true) {
                delay(BLE_TIMEOUT_CHECK_MILLIS)
                if (blePresent && !classicConnected.orFalse() &&
                    System.currentTimeMillis() - lastBleSightingMillis > BLE_PRESENCE_TIMEOUT_MILLIS
                ) {
                    blePresent = false
                    bleDeviceName = null
                    publish("ble-timeout")
                }
            }
        }
        publish("start")
    }

    /** Stops listening. Safe to call more than once. */
    public fun close() {
        watcherJob?.cancel()
        watcherJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Context.RECEIVER_NOT_EXPORTED
        } else {
            0
        }
        runCatching { context.registerReceiver(receiver, filter, flags) }
            .onSuccess { receiverRegistered = true }
    }

    private fun queryConnectedProfiles() {
        val bluetoothAdapter = adapter ?: return
        listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP).forEach { profile ->
            runCatching {
                bluetoothAdapter.getProfileProxy(
                    context,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(profileType: Int, proxy: BluetoothProfile) {
                            val connected = runCatching {
                                if (hasConnectPermission()) proxy.connectedDevices else emptyList()
                            }.getOrDefault(emptyList())
                            val device = connected.firstOrNull()
                            if (device != null) {
                                classicConnected = true
                                classicDeviceName = device.safeName()
                                publish(if (profileType == BluetoothProfile.HEADSET) "headset" else "a2dp")
                            }
                            runCatching { bluetoothAdapter.closeProfileProxy(profileType, proxy) }
                        }

                        override fun onServiceDisconnected(profileType: Int) = Unit
                    },
                    profile,
                )
            }
        }
    }

    private fun startBleWatch() {
        val plugin = blePlugin ?: return
        val prefix = blePrefix ?: return
        scope.launch {
            plugin.state.collect { state ->
                if (state == BluetoothAdapterState.POWERED_OFF) {
                    if (blePresent) {
                        blePresent = false
                        bleDeviceName = null
                        publish("ble-off")
                    }
                }
            }
        }
        if (adapter == null || !hasScanPermission()) return
        scope.launch {
            plugin.scan(BluetoothScanFilter(namePrefix = prefix))
                .catch { /* scanning stops when the adapter turns off; the state flow reports it */ }
                .collect { device ->
                    val name = device.name ?: return@collect
                    if (!name.startsWith(prefix, ignoreCase = true)) return@collect
                    lastBleSightingMillis = System.currentTimeMillis()
                    blePresent = true
                    bleDeviceName = name
                    publish("ble")
                }
        }
    }

    private fun publish(source: String) {
        val status = when {
            classicConnected.orFalse() -> CarLinkStatus.CONNECTED
            blePresent -> CarLinkStatus.CONNECTED
            classicConnected == false -> CarLinkStatus.DISCONNECTED
            else -> CarLinkStatus.UNKNOWN
        }
        val deviceName = classicDeviceName ?: bleDeviceName
        if (status == lastStatus && source == lastSource && deviceName == null) return
        lastStatus = status
        lastSource = source
        mutableEvents.tryEmit(
            CarLinkEvent(
                status = status,
                deviceName = deviceName,
                source = source,
                atMillis = System.currentTimeMillis(),
            ),
        )
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun BluetoothDevice.safeName(): String? =
        if (hasConnectPermission()) runCatching { name }.getOrNull() else null

    private fun Intent.bluetoothDevice(): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun Boolean?.orFalse(): Boolean = this == true

    private companion object {
        const val BLE_PRESENCE_TIMEOUT_MILLIS = 45_000L
        const val BLE_TIMEOUT_CHECK_MILLIS = 10_000L
    }
}
