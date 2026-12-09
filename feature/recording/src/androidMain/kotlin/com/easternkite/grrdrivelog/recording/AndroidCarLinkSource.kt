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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import run.thespot.weft.bluetooth.BluetoothAdapterState
import run.thespot.weft.bluetooth.BluetoothPlugin
import kotlin.coroutines.resume
import kotlin.comparisons.nullsLast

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
    private val selection: () -> RecorderSettings = { RecorderSettings() },
) : CarLinkSource, CarBluetoothDeviceCatalog {
    private val mutableEvents = MutableSharedFlow<CarLinkEvent>(
        replay = 1,
        extraBufferCapacity = 8,
    )
    override val events: SharedFlow<CarLinkEvent> = mutableEvents.asSharedFlow()

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val blePlugin: BluetoothPlugin? = bluetoothPlugin

    // A head unit usually connects both HEADSET and A2DP; one profile dropping must not clear the
    // link while the other is still up.
    private val connectedProfiles: MutableSet<Int> = mutableSetOf()
    private var classicObserved: Boolean = false
    private var classicDeviceName: String? = null
    private var classicDeviceAddress: String? = null
    private var blePresent: Boolean = false
    private var bleDeviceName: String? = null
    private var lastBleSightingMillis: Long = 0L
    private var lastStatus: CarLinkStatus? = null
    private var lastSource: String? = null
    private var lastDeviceName: String? = null
    private var lastDeviceAddress: String? = null

    private var receiverRegistered = false
    private var watcherJob: Job? = null
    private var bleStateJob: Job? = null
    private var bleScanJob: Job? = null
    private var recheckJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                    // Turning off already ends the link: waiting for STATE_OFF loses the last
                    // broadcast when the adapter shuts down while a session is running.
                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        acceptAdapterOff()
                    }
                }

                // The profile broadcasts are not guaranteed when the adapter switches off or the
                // head unit cuts the link, so the ACL drop is a second, blunter signal.
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.bluetoothDevice() ?: return
                    val address = device.safeAddress()
                    val name = device.safeName()
                    if (!selection().matchesCarBluetoothDevice(address, name)) return
                    classicObserved = true
                    connectedProfiles.clear()
                    classicDeviceName = null
                    classicDeviceAddress = null
                    publish("acl")
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = intent.bluetoothDevice() ?: return
                    val address = device.safeAddress()
                    val name = device.safeName()
                    if (!selection().matchesCarBluetoothDevice(address, name)) return

                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val profileType = if (intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) {
                        BluetoothProfile.HEADSET
                    } else {
                        BluetoothProfile.A2DP
                    }
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            classicObserved = true
                            connectedProfiles += profileType
                            classicDeviceName = name
                            classicDeviceAddress = address
                            publish(if (profileType == BluetoothProfile.HEADSET) "headset" else "a2dp")
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            classicObserved = true
                            connectedProfiles -= profileType
                            if (connectedProfiles.isEmpty()) {
                                classicDeviceName = null
                                classicDeviceAddress = null
                            }
                            publish("classic")
                        }
                    }
                }
            }
        }
    }

    override fun bondedDevices(): List<BondedBluetoothDevice> {
        if (!hasConnectPermission()) return emptyList()
        return runCatching {
            adapter?.bondedDevices.orEmpty()
                .map { device ->
                    BondedBluetoothDevice(
                        name = device.safeName(),
                        address = device.address,
                    )
                }
                .sortedWith(compareBy<BondedBluetoothDevice, String?>(nullsLast()) { it.name }.thenBy { it.address })
        }.getOrDefault(emptyList())
    }

    override fun canReadBondedDevices(): Boolean = hasConnectPermission() && adapter != null

    /**
     * Feeds an observation from a manifest-declared receiver that runs even when no screen is open.
     * The classic state is updated so a later BLE sighting cannot contradict it.
     */
    public fun accept(event: CarLinkEvent) {
        if (!selection().matchesCarBluetoothDevice(event.deviceAddress, event.deviceName)) return

        when (event.status) {
            CarLinkStatus.CONNECTED -> {
                classicObserved = true
                connectedProfiles += BluetoothProfile.HEADSET
                connectedProfiles += BluetoothProfile.A2DP
                classicDeviceName = event.deviceName
                classicDeviceAddress = event.deviceAddress
            }

            CarLinkStatus.DISCONNECTED -> {
                classicObserved = true
                connectedProfiles.clear()
                classicDeviceName = null
                classicDeviceAddress = null
            }

            CarLinkStatus.UNKNOWN -> Unit
        }
        publish(event.source ?: "receiver")
    }

    /**
     * Bluetooth was switched off (or is switching off), so nothing can still be connected.
     *
     * The same clear runs from the in-process receiver and from [accept]'s manifest-only sibling in
     * `:androidApp`, so a session that was started by the car link always sees the disconnect and
     * can schedule its stop.
     */
    public fun acceptAdapterOff() {
        classicObserved = true
        connectedProfiles.clear()
        classicDeviceName = null
        classicDeviceAddress = null
        blePresent = false
        bleDeviceName = null
        publish("adapter")
    }

    /** Registers the receiver, starts the BLE watch, and emits the current state. */
    public fun start() {
        registerReceiver()
        queryConnectedProfiles()
        startBleWatch()
        watcherJob = scope.launch {
            while (true) {
                delay(BLE_TIMEOUT_CHECK_MILLIS)
                // Safety net for a missed broadcast: a disabled adapter cannot hold a car link, and
                // this is what ends a session whose disconnect broadcast never arrived.
                if (!isAdapterEnabled() && (connectedProfiles.isNotEmpty() || !classicObserved)) {
                    acceptAdapterOff()
                }
                if (blePresent && !classicConnected().orFalse() &&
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
        bleStateJob?.cancel()
        bleStateJob = null
        bleScanJob?.cancel()
        bleScanJob = null
        recheckJob?.cancel()
        recheckJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
    }

    /**
     * Answers whether the selected car is really connected, by asking the Bluetooth profiles now.
     *
     * The controller calls this at the end of the stop grace window: the event that scheduled the stop
     * is one observation, and a presence callback, a single profile dropping or a head unit that came
     * back without a broadcast leaves it wrong. A true answer also repairs the tracked state and
     * publishes `CONNECTED`, which is what cancels the pending stop in the UI.
     */
    override suspend fun confirmConnected(): Boolean? {
        val currentSelection = selection()
        if (!currentSelection.hasCarBluetoothSelection()) return null
        if (adapter == null || !hasConnectPermission()) return null
        val connected = probeProfiles()
        if (connected.isEmpty()) return false
        classicObserved = true
        connectedProfiles += connected
        classicDeviceName = currentSelection.selectedCarBluetoothName
        classicDeviceAddress = currentSelection.selectedCarBluetoothAddress
        publish("recheck")
        return true
    }

    /**
     * Closes the link only after the profiles agree it is gone.
     *
     * `CompanionDeviceService.onDeviceDisappeared` fires on a transient presence loss (the car is
     * parked under a metal roof, the head unit naps), and the source used to freeze that single callback
     * into a DISCONNECTED state with no way back. It is advisory now: the profiles are asked again, and a
     * link that is still up is published as CONNECTED instead of being allowed to end the drive.
     * Returns whether the disconnect was confirmed.
     */
    public suspend fun confirmDisconnected(): Boolean {
        val currentSelection = selection()
        if (!currentSelection.hasCarBluetoothSelection()) {
            accept(presenceEvent(CarLinkStatus.DISCONNECTED, currentSelection))
            return true
        }
        if (adapter == null || !hasConnectPermission()) {
            // Without the permission the profiles cannot be read; the platform's callback is the only
            // evidence left, so it stands rather than being ignored.
            accept(presenceEvent(CarLinkStatus.DISCONNECTED, currentSelection))
            return true
        }
        val connected = probeProfiles()
        if (connected.isNotEmpty()) {
            classicObserved = true
            connectedProfiles += connected
            classicDeviceName = currentSelection.selectedCarBluetoothName
            classicDeviceAddress = currentSelection.selectedCarBluetoothAddress
            publish("presence-recheck")
            return false
        }
        classicObserved = true
        connectedProfiles.clear()
        classicDeviceName = null
        classicDeviceAddress = null
        publish("presence-confirmed")
        return true
    }

    /** The event an advisory presence callback stands for, carrying the selected car's identity. */
    private fun presenceEvent(status: CarLinkStatus, settings: RecorderSettings): CarLinkEvent =
        CarLinkEvent(
            status = status,
            deviceName = settings.selectedCarBluetoothName,
            deviceAddress = settings.selectedCarBluetoothAddress,
            source = "presence",
        )

    /**
     * Asks the platform which of [BluetoothProfile.HEADSET] and [BluetoothProfile.A2DP] the selected car
     * is on right now, and returns those profile ids.
     *
     * `getProfileProxy` calls back asynchronously and may never call back at all (the profile service can
     * be down), so each probe is bounded by [PROFILE_PROBE_TIMEOUT_MILLIS] and a timeout reads as "this
     * profile is not connected".
     */
    private suspend fun probeProfiles(): Set<Int> {
        val found = mutableSetOf<Int>()
        listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP).forEach { profile ->
            if (probeProfile(profile)) found += profile
        }
        return found
    }

    private suspend fun probeProfile(profile: Int): Boolean = withTimeoutOrNull(PROFILE_PROBE_TIMEOUT_MILLIS) {
        suspendCancellableCoroutine { continuation ->
            val bluetoothAdapter = adapter
            if (bluetoothAdapter == null || !hasConnectPermission()) {
                if (continuation.isActive) continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            val requested = runCatching {
                bluetoothAdapter.getProfileProxy(
                    context,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(profileType: Int, proxy: BluetoothProfile) {
                            val connected = runCatching { proxy.connectedDevices.orEmpty() }
                                .getOrDefault(emptyList())
                                .any { device ->
                                    selection().matchesCarBluetoothDevice(device.safeAddress(), device.safeName())
                                }
                            runCatching { bluetoothAdapter.closeProfileProxy(profileType, proxy) }
                            if (continuation.isActive) continuation.resume(connected)
                        }

                        override fun onServiceDisconnected(profileType: Int) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                    profile,
                )
            }.getOrDefault(false)
            if (!requested && continuation.isActive) continuation.resume(false)
        }
    } ?: false

    /**
     * Re-reads the real link every few seconds while the last event says the car is gone.
     *
     * This is the other half of the false-disconnect repair: even inside the two-minute grace window a
     * head unit that came back without a broadcast would otherwise keep the state DISCONNECTED until the
     * listener was rebuilt. The loop stops as soon as any event moves the status away from DISCONNECTED.
     */
    private fun ensureGraceRecheck(running: Boolean) {
        if (!running) {
            recheckJob?.cancel()
            recheckJob = null
            return
        }
        if (recheckJob?.isActive == true) return
        recheckJob = scope.launch {
            repeat(GRACE_RECHECK_ATTEMPTS) {
                delay(GRACE_RECHECK_INTERVAL_MILLIS)
                if (lastStatus != CarLinkStatus.DISCONNECTED) return@launch
                val connected = probeProfiles()
                if (connected.isNotEmpty()) {
                    classicObserved = true
                    connectedProfiles += connected
                    classicDeviceName = selection().selectedCarBluetoothName
                    classicDeviceAddress = selection().selectedCarBluetoothAddress
                    publish("grace-recheck")
                    return@launch
                }
            }
        }
    }

    override fun onCarSelectionChanged() {
        bleStateJob?.cancel()
        bleStateJob = null
        bleScanJob?.cancel()
        bleScanJob = null

        connectedProfiles.clear()
        classicObserved = false
        classicDeviceName = null
        classicDeviceAddress = null
        blePresent = false
        bleDeviceName = null
        lastBleSightingMillis = 0L
        lastStatus = null
        lastSource = null
        lastDeviceName = null
        lastDeviceAddress = null

        queryConnectedProfiles()
        startBleWatch()
        publish("selection")
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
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
                            val device = connected.firstOrNull { candidate ->
                                selection().matchesCarBluetoothDevice(candidate.safeAddress(), candidate.safeName())
                            }
                            if (device != null) {
                                classicObserved = true
                                connectedProfiles += profileType
                                classicDeviceName = device.safeName()
                                classicDeviceAddress = device.safeAddress()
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
        bleStateJob?.cancel()
        bleStateJob = null
        bleScanJob?.cancel()
        bleScanJob = null

        val currentSelection = selection()
        if (!currentSelection.hasCarBluetoothSelection()) return
        val plugin = blePlugin ?: return
        val prefix = currentSelection.selectedCarBluetoothName?.trim()?.takeIf { it.isNotEmpty() } ?: return

        bleStateJob = scope.launch {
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
        bleScanJob = scope.launch {
            // The platform filter is case-sensitive, so apply the selected prefix here instead.
            plugin.scan()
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
        val currentSelection = selection()
        val selected = currentSelection.hasCarBluetoothSelection()
        val status = when {
            !selected -> CarLinkStatus.UNKNOWN
            classicConnected().orFalse() -> CarLinkStatus.CONNECTED
            blePresent -> CarLinkStatus.CONNECTED
            classicObserved -> CarLinkStatus.DISCONNECTED
            else -> CarLinkStatus.UNKNOWN
        }
        val deviceName = classicDeviceName ?: bleDeviceName ?: currentSelection.selectedCarBluetoothName
        val deviceAddress = classicDeviceAddress ?: currentSelection.selectedCarBluetoothAddress
        if (status == lastStatus && source == lastSource && deviceName == lastDeviceName &&
            deviceAddress == lastDeviceAddress
        ) {
            return
        }
        lastStatus = status
        lastSource = source
        lastDeviceName = deviceName
        lastDeviceAddress = deviceAddress
        mutableEvents.tryEmit(
            CarLinkEvent(
                status = status,
                deviceName = deviceName,
                deviceAddress = deviceAddress,
                source = source,
                atMillis = System.currentTimeMillis(),
            ),
        )
        // A car that came back without a broadcast is still repairable while the grace window runs.
        ensureGraceRecheck(running = status == CarLinkStatus.DISCONNECTED && selected)
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun BluetoothDevice.safeName(): String? =
        if (hasConnectPermission()) runCatching { name }.getOrNull() else null

    private fun BluetoothDevice.safeAddress(): String? =
        if (hasConnectPermission()) runCatching { address }.getOrNull() else null

    private fun Intent.bluetoothDevice(): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun RecorderSettings.hasCarBluetoothSelection(): Boolean =
        !selectedCarBluetoothAddress.isNullOrBlank() || !selectedCarBluetoothName.isNullOrBlank()

    private fun classicConnected(): Boolean? = if (classicObserved) connectedProfiles.isNotEmpty() else null

    /** False only when the platform says the adapter exists and is switched off. */
    private fun isAdapterEnabled(): Boolean = runCatching { adapter?.isEnabled }.getOrNull() ?: true

    private fun Boolean?.orFalse(): Boolean = this == true

    private companion object {
        const val BLE_PRESENCE_TIMEOUT_MILLIS = 45_000L
        const val BLE_TIMEOUT_CHECK_MILLIS = 10_000L

        /** Bound on one `getProfileProxy` round; the profile service can be down or never answer. */
        const val PROFILE_PROBE_TIMEOUT_MILLIS = 1_500L

        /** How often the grace window re-reads the real link while the car is reported gone. */
        const val GRACE_RECHECK_INTERVAL_MILLIS = 5_000L

        /** Ten minutes of re-reads; a longer absence is a real disconnect, not a stale observation. */
        const val GRACE_RECHECK_ATTEMPTS = 120
    }
}
