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
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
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
 * Detects a car link from every channel the phone offers, and lets [CarLinkArbiter] decide.
 *
 * The channels are:
 *
 * 1. The classic Bluetooth profiles a head unit uses for calls and media (`HEADSET`, `A2DP`):
 *    connection-state broadcasts, an `ACL` connect/disconnect, and a profile proxy query for the case
 *    where the app opens while already paired and connected in the car.
 * 2. The phone's audio route (`AudioManager`). A car whose audio is the phone's output is attached,
 *    and this channel keeps answering on a platform whose `getConnectedDevices()` does not — the
 *    GRANDEUR with Android Auto on One UI 9, where the profile query stays silent and the app used to
 *    sit on `연결 확인 중` with the engine running.
 * 3. Weft's BLE central (`weft-bluetooth`) for cars that expose a BLE advertisement (digital key or
 *    wireless projection). A sighting marks the car present; 45 s without one clears it so a car that
 *    parks and powers down still ends the session.
 * 4. The OS presence callback (`CompanionDeviceManager`), which is a hint rather than a link.
 *
 * The adapter is the fifth witness, fed by the controller from live telemetry
 * ([CarLinkArbiter.onObd]). A missing `BLUETOOTH_CONNECT` grant is not an error here: the source stays
 * `UNKNOWN` and the user can still start manually.
 */
public class AndroidCarLinkSource(
    private val context: Context,
    bluetoothPlugin: BluetoothPlugin?,
    private val scope: CoroutineScope,
    private val selection: () -> RecorderSettings = { RecorderSettings() },
) : CarLinkSource, CarBluetoothDeviceCatalog {
    // `DROP_OLDEST` keeps the newest observation when a slow collector lets the buffer fill. A status
    // stream has no use for the older entries, and a recovery `CONNECTED` is exactly the one that must
    // not be refused: refusing it left the app on `DISCONNECTED` with the grace stop still running.
    private val mutableEvents = MutableSharedFlow<CarLinkEvent>(
        replay = 1,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: SharedFlow<CarLinkEvent> = mutableEvents.asSharedFlow()

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val blePlugin: BluetoothPlugin? = bluetoothPlugin

    // One record per channel, and one place that compares them. The per-profile state lives inside the
    // arbiter so a single profile dropping cannot clear the link while the other is still up.
    private val arbiter = CarLinkArbiter()

    private val deduper = CarLinkEventDeduper()
    private var classicDeviceName: String? = null
    private var classicDeviceAddress: String? = null
    private var blePresent: Boolean = false
    private var bleDeviceName: String? = null
    private var lastBleSightingMillis: Long = 0L
    private var lastStatus: CarLinkStatus? = null

    /** The last adapter link state this source published, so a stable link is not re-announced. */
    private var adapterLinkState: Boolean? = null

    private var receiverRegistered = false
    private var watcherJob: Job? = null
    private var bleStateJob: Job? = null
    private var bleScanJob: Job? = null
    private var recheckJob: Job? = null

    /**
     * How many times [confirmConnected] has been asked, since the process started.
     *
     * The presence callback re-reads the profiles on every appearance, including one for a device that
     * is not the selected car (that re-read is what stops a stale association from ending a live drive).
     * The call happens inside `appScope`, out of reach of a test's spy, so this counter is the seam the
     * callback's test reads: it is a count, not state, and nothing in the app reads it.
     */
    public var confirmConnectedCallCount: Int = 0
        private set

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

                // The ACL transport coming up is the one signal a car linked over a profile the query
                // will not answer still produces. It is a witness, not a profile: it says the phone and
                // the head unit are talking, and the arbiter decides what that means.
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.bluetoothDevice() ?: return
                    val address = device.safeAddress()
                    val name = device.safeName()
                    if (!selection().matchesCarBluetoothDevice(address, name)) return
                    acceptAclConnected(name, address)
                }

                // The profile broadcasts are not guaranteed when the adapter switches off or the
                // head unit cuts the link, so the ACL drop is a second, blunter signal. It is the one
                // signal that really does take every profile with it.
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.bluetoothDevice() ?: return
                    val address = device.safeAddress()
                    val name = device.safeName()
                    if (!selection().matchesCarBluetoothDevice(address, name)) return
                    arbiter.onLinkDown(System.currentTimeMillis())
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
                    val profile = profileType.toClassicProfile()
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            // Only this profile is evidence: the head unit may well hold the other one
                            // too, but that is for its own broadcast to say.
                            arbiter.onProfile(profile, connected = true, atMillis = System.currentTimeMillis())
                            classicDeviceName = name
                            classicDeviceAddress = address
                            publish(if (profileType == BluetoothProfile.HEADSET) "headset" else "a2dp")
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            arbiter.onProfile(profile, connected = false, atMillis = System.currentTimeMillis())
                            if (arbiter.classic.connectedProfiles.isEmpty()) {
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
     * Whether [deviceAddress] is the car the user selected, when the selection carries a MAC.
     *
     * A `CompanionDeviceManager` association can outlive the car it was made for: the driver buys a
     * new head unit, or the chooser returned the wireless Android Auto dongle and the app adopted it
     * as the selection. The presence callback names the device that appeared, so a start for a device
     * that is not the selection is a foreground service and a "waiting for the car" notification for
     * a car that is not there. A selection that only carries a name cannot be checked here and is let
     * through — the profile probe right after the callback decides what the link really is.
     */
    public fun isSelectedCarAddress(deviceAddress: String?): Boolean =
        CarLinkSelection.isSelectedCarAddress(deviceAddress, selection().selectedCarBluetoothAddress)

    /**
     * Feeds an observation from a manifest-declared receiver that runs even when no screen is open.
     *
     * [profile] names the profile the broadcast was about, and it is what makes the observation
     * usable: the two classic broadcasts used to be folded into one boolean before they got here, so a
     * single `A2DP` drop cleared the hands-free link as well and started the stop countdown. A
     * `CONNECTED` observation that names no profile is not evidence of a connection — a presence
     * callback is exactly that — so it changes nothing, and the caller re-reads the profiles instead.
     *
     * Returns whether the observation was about the selected car at all.
     */
    public fun accept(event: CarLinkEvent, profile: ClassicLinkProfile? = null): Boolean {
        if (!selection().matchesCarBluetoothDevice(event.deviceAddress, event.deviceName)) return false
        val atMillis = event.atMillis.takeIf { it > 0L } ?: System.currentTimeMillis()

        when (event.status) {
            CarLinkStatus.CONNECTED -> {
                if (profile == null) return false
                arbiter.onProfile(profile, connected = true, atMillis = atMillis)
                classicDeviceName = event.deviceName ?: classicDeviceName
                classicDeviceAddress = event.deviceAddress ?: classicDeviceAddress
            }

            CarLinkStatus.DISCONNECTED -> {
                if (profile == null) {
                    // No profile named: the whole link is down (an ACL drop, or an absence the query
                    // confirmed), so every profile goes with it.
                    arbiter.onLinkDown(atMillis)
                    classicDeviceName = null
                    classicDeviceAddress = null
                } else {
                    arbiter.onProfile(profile, connected = false, atMillis = atMillis)
                    if (arbiter.classic.connectedProfiles.isEmpty()) {
                        classicDeviceName = null
                        classicDeviceAddress = null
                    }
                }
            }

            CarLinkStatus.UNKNOWN -> Unit
        }
        publish(event.source ?: "receiver")
        return true
    }

    /**
     * The transport link to the selected car came up (`ACTION_ACL_CONNECTED`).
     *
     * Kept apart from [accept] because a `CONNECTED` observation without a profile is not a profile
     * claim: this names the ACL witness, which is exactly what a head unit whose profile query stays
     * silent still produces. Returns whether the device was the selected car.
     */
    public fun acceptAclConnected(deviceName: String?, deviceAddress: String?): Boolean {
        if (!selection().matchesCarBluetoothDevice(deviceAddress, deviceName)) return false
        arbiter.onLinkUp(System.currentTimeMillis())
        classicDeviceName = deviceName ?: classicDeviceName
        classicDeviceAddress = deviceAddress ?: classicDeviceAddress
        publish("acl")
        return true
    }

    /**
     * The OS presence subscription saw the associated device appear or disappear.
     *
     * It is fed to the arbiter instead of being turned into a status here: an appearance raises
     * `차량 신호 감지` and keeps the app from calling the car absent, but only a profile, the ACL, the
     * audio route or live adapter data may say the car is really linked. The old code re-read the
     * profiles and dropped the callback's own fact entirely, so a platform that never answers the query
     * had nothing at all to go on.
     */
    public fun acceptPresence(appeared: Boolean, deviceAddress: String?) {
        if (!isSelectedCarAddress(deviceAddress)) return
        if (!selection().hasCarBluetoothSelection()) return
        arbiter.onPresence(appeared, System.currentTimeMillis())
        publish("presence")
    }

    /**
     * Bluetooth was switched off (or is switching off), so nothing can still be connected.
     *
     * The same clear runs from the in-process receiver and from [accept]'s manifestation in
     * `:androidApp`, so a session that was started by the car link always sees the disconnect and
     * can schedule its stop.
     */
    public fun acceptAdapterOff() {
        arbiter.onLinkDown(System.currentTimeMillis())
        classicDeviceName = null
        classicDeviceAddress = null
        blePresent = false
        bleDeviceName = null
        publish("adapter")
    }

    /** Live adapter data: an ELM327 answering from the car is in the car. */
    public fun acceptObdTelemetry(answered: Boolean) {
        arbiter.onObd(answered, System.currentTimeMillis())
    }

    /**
     * The adapter witness, fed by the controller on every poll.
     *
     * Only a positive answer is published: the arbiter needs to hear that the adapter is alive, while
     * the absence of an adapter is already represented by every other channel going quiet (the
     * liveness rule in the controller ends that drive). Publishing `true` repeatedly is harmless — the
     * deduper collapses an unchanged status — but it is what lets this source emit `CONNECTED` on a
     * phone whose profile query never answers.
     */
    override fun onAdapterEvidence(answered: Boolean) {
        acceptObdTelemetry(answered)
        if (answered) publish("obd")
    }

    /**
     * The adapter link itself: the ELM327 is plugged into this car, so a standing link is the car being
     * present even before the ECU is asked anything.
     *
     * This is the witness the 14:54 standby screen was missing: with the recording not yet running the
     * adapter is linked but never polled, so `onAdapterEvidence` never fired and a phone whose profile
     * query answers "nothing" stayed on `연결 확인 중` with the car plainly attached. The link is fed to the
     * arbiter on every OBD loop tick; the deduper keeps a stable answer from becoming an event storm.
     */
    override fun onAdapterLink(connected: Boolean) {
        arbiter.onObdLink(connected, System.currentTimeMillis())
        // The arbiter needs the refresh (the witness expires), the stream needs a publish only when the
        // answer changed: a stable link must not become one event per poll tick.
        if (adapterLinkState == connected) return
        adapterLinkState = connected
        publish("obd_link")
    }

    /** Registers the receiver, starts the BLE watch, and emits the current state. */
    public fun start() {
        registerReceiver()
        queryConnectedProfiles()
        pollAudioRoute()
        startBleWatch()
        watcherJob = scope.launch {
            while (true) {
                delay(WATCH_INTERVAL_MILLIS)
                // Safety net for a missed broadcast: a disabled adapter cannot hold a car link, and
                // this is what ends a session whose disconnect broadcast never arrived.
                if (!isAdapterEnabled() && (arbiter.classic.connectedProfiles.isNotEmpty() || !arbiter.classic.observed)) {
                    acceptAdapterOff()
                }
                if (blePresent && arbiter.classic.connectedOrNull != true &&
                    System.currentTimeMillis() - lastBleSightingMillis > BLE_PRESENCE_TIMEOUT_MILLIS
                ) {
                    blePresent = false
                    bleDeviceName = null
                }
                // The audio route is the channel that answers when the profiles do not, so it is
                // re-read on every watch tick rather than only when something else happened.
                pollAudioRoute()
                publish("watch")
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
     * Answers whether the selected car is really connected, right now.
     *
     * The controller calls this at the end of the stop grace window: the event that scheduled the stop
     * is one observation, and a presence callback, a single profile dropping or a head unit that came
     * back without a broadcast leaves it wrong. A true answer also repairs the tracked state and
     * publishes `CONNECTED`, which is what cancels the pending stop in the UI.
     *
     * `null` is reserved for "this host cannot tell" — no car selected, no adapter, no `BLUETOOTH_CONNECT`
     * grant, or no channel that answered. It used to be returned whenever a query was slow, and the
     * controller read it as a disconnect.
     */
    override suspend fun confirmConnected(): Boolean? {
        confirmConnectedCallCount += 1
        val currentSelection = selection()
        if (!currentSelection.hasCarBluetoothSelection()) return null
        if (adapter == null || !hasConnectPermission()) return null
        pollAudioRoute()
        probeProfiles()
        return when (arbiter.evaluate(System.currentTimeMillis()).verdict) {
            CarLinkVerdict.LINKED -> {
                classicDeviceName = classicDeviceName ?: currentSelection.selectedCarBluetoothName
                classicDeviceAddress = classicDeviceAddress ?: currentSelection.selectedCarBluetoothAddress
                publish("recheck")
                true
            }

            CarLinkVerdict.ABSENT -> false
            CarLinkVerdict.AWAITING, CarLinkVerdict.PRESENT_UNCONFIRMED -> null
        }
    }

    /**
     * Closes the link only after the evidence agrees it is gone.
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
        pollAudioRoute()
        probeProfiles()
        return when (arbiter.evaluate(System.currentTimeMillis()).verdict) {
            // Still linked: neither an absence nor a query that never answered confirms anything. An
            // unanswered query used to be enough to declare one, which published a fresh DISCONNECTED
            // and re-armed the two-minute stop on a presence blip.
            CarLinkVerdict.LINKED -> {
                publish("presence-recheck")
                false
            }

            CarLinkVerdict.ABSENT -> {
                publish("presence-confirmed")
                true
            }

            CarLinkVerdict.AWAITING, CarLinkVerdict.PRESENT_UNCONFIRMED -> false
        }
    }

    /** The event an advisory presence callback stands for, carrying the selected car's identity. */
    private fun presenceEvent(status: CarLinkStatus, settings: RecorderSettings): CarLinkEvent =
        CarLinkEvent(
            status = status,
            deviceName = settings.selectedCarBluetoothName,
            deviceAddress = settings.selectedCarBluetoothAddress,
            source = "presence",
        )

    /** One round-set's answer: the verdict, plus which profiles answered as connected. */
    private data class ProfileProbeResult(
        val verdict: CarLinkProbe,
        val connectedProfiles: Set<ClassicLinkProfile>,
    )

    /**
     * Asks the platform which of `HEADSET` and `A2DP` the selected car is on right now.
     *
     * `getProfileProxy` calls back asynchronously and may never call back at all (the profile service
     * can be down, or the stack can be busy), so each probe is bounded by
     * [PROFILE_PROBE_TIMEOUT_MILLIS]. Silence is `null`, not `false`: a round that never answered is
     * repeated up to [PROFILE_PROBE_ROUNDS] times before it counts as no answer. Reading silence as
     * "not connected" is what let a live drive end as `bt_grace` at the two-minute mark.
     *
     * The round is fed to the arbiter on the way out: a round that answered "not connected" for both
     * profiles is the only case in which the profiles may claim an absence, and it used to be dropped
     * on the floor (`confirmConnected` turned it into a `false` return value and the tracked state kept
     * whatever it had).
     */
    private suspend fun probeProfiles(): ProfileProbeResult {
        repeat(PROFILE_PROBE_ROUNDS) { round ->
            val answers = coroutineScope {
                PROBED_PROFILES
                    .map { profile -> async { profile to probeProfile(profile) } }
                    .awaitAll()
            }
            val verdict = CarLinkProbePolicy.verdict(answers.map { it.second })
            val connectedProfiles = answers.filter { it.second == true }.map { it.first }.toSet()
            arbiter.onProbe(verdict, connectedProfiles, System.currentTimeMillis())
            val result = ProfileProbeResult(verdict = verdict, connectedProfiles = connectedProfiles)
            if (!CarLinkProbePolicy.needsAnotherRound(verdict, round, PROFILE_PROBE_ROUNDS)) return result
            delay(PROFILE_PROBE_RETRY_MILLIS)
        }
        return ProfileProbeResult(CarLinkProbe.UNKNOWN, emptySet())
    }

    private suspend fun probeProfile(profile: ClassicLinkProfile): Boolean? =
        withTimeoutOrNull(PROFILE_PROBE_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val bluetoothAdapter = adapter
                if (bluetoothAdapter == null || !hasConnectPermission()) {
                    if (continuation.isActive) continuation.resume(null)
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
                                // The profile service went away: this round has no answer to give.
                                if (continuation.isActive) continuation.resume(null)
                            }
                        },
                        profile.platformProfileId,
                    )
                }.getOrDefault(false)
                if (!requested && continuation.isActive) continuation.resume(null)
            }
        }

    /**
     * Reads whether the phone's audio is currently going to the selected car.
     *
     * Two device families count: a Bluetooth media/telephony sink whose product name carries the
     * selected car's name, and a USB audio sink that names Android Auto (the wired projection path).
     * Silence is not an absence here — this channel is positive evidence only — so a driver playing
     * from the radio cannot end a drive by turning the media source away from Bluetooth.
     */
    private fun pollAudioRoute() {
        val manager = audioManager ?: return
        val settings = selection()
        if (!settings.hasCarBluetoothSelection()) return
        val selectedName = settings.selectedCarBluetoothName?.trim()?.takeIf { it.isNotEmpty() }
        val devices = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
            .getOrNull() ?: return
        val routed = devices.any { device ->
            val name = runCatching { device.productName?.toString() }.getOrNull().orEmpty()
            when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                -> selectedName != null && name.contains(selectedName, ignoreCase = true)

                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                -> name.contains(ANDROID_AUTO_AUDIO_LABEL, ignoreCase = true)

                else -> false
            }
        }
        arbiter.onAudioRoute(if (routed) true else null, System.currentTimeMillis())
    }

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
                val probe = probeProfiles()
                if (probe.verdict == CarLinkProbe.CONNECTED) {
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

        arbiter.reset()
        classicDeviceName = null
        classicDeviceAddress = null
        blePresent = false
        bleDeviceName = null
        lastBleSightingMillis = 0L
        deduper.clear()
        lastStatus = null

        queryConnectedProfiles()
        pollAudioRoute()
        startBleWatch()
        publish("selection")
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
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
        PROBED_PROFILES.forEach { profile ->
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
                                arbiter.onProfile(profile, connected = true, atMillis = System.currentTimeMillis())
                                classicDeviceName = device.safeName()
                                classicDeviceAddress = device.safeAddress()
                                publish(if (profile == ClassicLinkProfile.HEADSET) "headset" else "a2dp")
                            }
                            runCatching { bluetoothAdapter.closeProfileProxy(profileType, proxy) }
                        }

                        override fun onServiceDisconnected(profileType: Int) = Unit
                    },
                    profile.platformProfileId,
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

    /**
     * Publishes the verdict the arbiter reaches.
     *
     * [trigger] names what made the source look (a broadcast, the watch tick, the adapter), and it is
     * used only as the fallback label: the event's own `source` is the witness that decided, so a watch
     * tick that reaches the same verdict with the same witness produces the same event and the deduper
     * drops it. A per-tick source would have made every ten seconds look like news — and a `CONNECTED`
     * repeating every ten seconds is exactly what a grace stop cannot survive ([CarTriggerPolicy] reads
     * any `CONNECTED` while recording as a cancel).
     */
    private fun publish(trigger: String) {
        val currentSelection = selection()
        val selected = currentSelection.hasCarBluetoothSelection()
        val now = System.currentTimeMillis()
        val evidence = arbiter.evaluate(now)
        val status = when {
            !selected -> CarLinkStatus.UNKNOWN
            evidence.verdict == CarLinkVerdict.LINKED -> CarLinkStatus.CONNECTED
            // A BLE sighting says the car is here; it cannot say a head unit is attached, so it is
            // reported as connected with [CarLinkConfidence.PRESUMED] rather than silently dropped.
            blePresent -> CarLinkStatus.CONNECTED
            evidence.verdict == CarLinkVerdict.ABSENT -> CarLinkStatus.DISCONNECTED
            else -> CarLinkStatus.UNKNOWN
        }
        val confidence = when {
            status != CarLinkStatus.CONNECTED -> CarLinkConfidence.NONE
            evidence.verdict == CarLinkVerdict.LINKED -> CarLinkConfidence.CONFIRMED
            else -> CarLinkConfidence.PRESUMED
        }
        val witness = evidence.deciding ?: if (blePresent) CarWitness.PRESENCE else null
        val deviceName = classicDeviceName ?: bleDeviceName ?: currentSelection.selectedCarBluetoothName
        val deviceAddress = classicDeviceAddress ?: currentSelection.selectedCarBluetoothAddress
        val event = CarLinkEvent(
            status = status,
            deviceName = deviceName,
            deviceAddress = deviceAddress,
            source = witness?.tag ?: trigger,
            atMillis = now,
            confidence = confidence,
            witness = witness,
        )
        if (deduper.isDuplicate(event)) {
            // The status may repeat while the evidence behind it moves; the controller does not need
            // that, but the grace re-check does, so the last status is kept regardless.
            lastStatus = status
            return
        }
        // Emit first, remember second: an event the stream refused must stay publishable, because the
        // one it loses is the recovery `CONNECTED` that cancels a pending stop.
        if (!mutableEvents.tryEmit(event)) return
        deduper.record(event)
        lastStatus = status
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

    /** False only when the platform says the adapter exists and is switched off. */
    private fun isAdapterEnabled(): Boolean = runCatching { adapter?.isEnabled }.getOrNull() ?: true

    private val ClassicLinkProfile.platformProfileId: Int
        get() = when (this) {
            ClassicLinkProfile.HEADSET -> BluetoothProfile.HEADSET
            ClassicLinkProfile.A2DP -> BluetoothProfile.A2DP
        }

    private fun Int.toClassicProfile(): ClassicLinkProfile =
        if (this == BluetoothProfile.HEADSET) ClassicLinkProfile.HEADSET else ClassicLinkProfile.A2DP

    private companion object {
        const val BLE_PRESENCE_TIMEOUT_MILLIS = 45_000L

        /** One watch tick: the BLE timeout check and the audio-route re-read share it. */
        const val WATCH_INTERVAL_MILLIS = 10_000L

        /** The label the platform gives the audio sink of a wired Android Auto projection. */
        const val ANDROID_AUTO_AUDIO_LABEL = "Android Auto"

        /** The two classic profiles a head unit uses; both are asked on every probe. */
        val PROBED_PROFILES = listOf(ClassicLinkProfile.HEADSET, ClassicLinkProfile.A2DP)

        /** Bound on one `getProfileProxy` round; the profile service can be down or never answer. */
        const val PROFILE_PROBE_TIMEOUT_MILLIS = 1_500L

        /** Rounds spent on a query that never answered, before silence counts as "cannot tell". */
        const val PROFILE_PROBE_ROUNDS = 3

        /** Gap between those rounds: long enough for a busy Bluetooth stack to answer again. */
        const val PROFILE_PROBE_RETRY_MILLIS = 700L

        /** How often the grace window re-reads the real link while the car is reported gone. */
        const val GRACE_RECHECK_INTERVAL_MILLIS = 5_000L

        /** Ten minutes of re-reads; a longer absence is a real disconnect, not a stale observation. */
        const val GRACE_RECHECK_ATTEMPTS = 120
    }
}
