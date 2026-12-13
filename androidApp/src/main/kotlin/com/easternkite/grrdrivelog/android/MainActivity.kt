package com.easternkite.grrdrivelog.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.home.GrrApp
import com.easternkite.grrdrivelog.home.GrrHostActions
import com.easternkite.grrdrivelog.recording.BondedBluetoothDevice
import kotlinx.coroutines.launch
import java.io.File
import java.util.TimeZone

/** The single screen host and adapter for actions that require the Android lifecycle. */
class MainActivity : ComponentActivity(), GrrHostActions {
    private val app: GrrApplication by lazy { application as GrrApplication }
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            app.controller.refreshCarBluetoothDevices()
            app.controller.refreshObdPermission()
            refreshCarPresence()
        }

    /** Result of the CompanionDeviceManager chooser started by [requestCarDeviceAccess]. */
    private val companionChooser =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) {
                // A cancelled chooser used to look like the button doing nothing at all.
                publishCarPresence(
                    associated = CarPresence.isAssociated(this, selectedCarAddress()),
                    message = "기기 연결을 취소했습니다",
                )
                return@registerForActivityResult
            }
            val address = CarPresence.associationFromResult(this, result.data)
                ?: CarPresence.associatedAddresses(this).lastOrNull()
            if (address == null) {
                publishCarPresence(
                    associated = false,
                    message = "기기 연결은 되었지만 주소를 읽지 못했습니다. 다시 시도해 주세요",
                )
                return@registerForActivityResult
            }
            val failure = CarPresence.startObserving(this, address)
            publishCarPresence(associated = failure == null, message = failure)
            if (!address.equals(selectedCarAddress(), ignoreCase = true)) {
                adoptAssociatedDevice(address)
            }
        }

    /** Clears the "opening the system window" caption if the platform never answers. */
    private val presenceWatchdog = Handler(Looper.getMainLooper())
    private var presenceWatchdogTask: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestMissingPermissions()

        setContent {
            GrrApp(
                weft = app.weft,
                entries = app.navEntries,
                controller = app.navController,
                offsetMillis = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong(),
                hostActions = this,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        app.controller.setAppInForeground(true)
        app.onAppVisibilityChanged(true)
        refreshCarPresence()
        refreshDriveHealth()
    }

    override fun onStop() {
        app.controller.setAppInForeground(false)
        app.onAppVisibilityChanged(false)
        super.onStop()
    }

    override fun startRecording() {
        requestMissingPermissions()
        DriveSessionService.start(this)
        app.controller.startManual()
    }

    override fun requestBluetoothPermission() {
        requestMissingPermissions()
    }

    /**
     * Associates the selected car with the OS so it can wake the app in the background.
     *
     * The chooser is the platform's own device list; picking the car there is the one consent
     * Android 14 needs before it will call [CarCompanionService] and allow a foreground-service start
     * from the background.
     */
    override fun requestCarDeviceAccess() {
        val settings = app.controller.state.value.settings
        val address = settings.selectedCarBluetoothAddress
        val name = settings.selectedCarBluetoothName
        if (address.isNullOrBlank() && name.isNullOrBlank()) {
            publishCarPresence(
                associated = false,
                message = "차량 블루투스 기기를 먼저 선택하세요",
            )
            return
        }
        if (!CarPresence.isSupported) {
            publishCarPresence(
                associated = false,
                message = "이 Android 버전에서는 블루투스 알림으로 자동 기록합니다",
            )
            return
        }
        // The system chooser can take a moment to appear (it may start a scan first), so the row
        // switches to a progress caption the instant the button is pressed and a watchdog clears
        // it if the platform never answers.
        publishCarPresence(
            associated = CarPresence.isAssociated(this, address),
            message = null,
            requesting = true,
        )
        startPresenceWatchdog()
        CarPresence.requestAssociation(
            context = this,
            deviceAddress = address,
            deviceName = name,
            onChooser = { intentSender: IntentSender ->
                publishCarPresence(associated = CarPresence.isAssociated(this, address))
                companionChooser.launch(IntentSenderRequest.Builder(intentSender).build())
            },
            onAssociated = { associatedAddress ->
                val failure = CarPresence.startObserving(this, associatedAddress)
                publishCarPresence(associated = failure == null, message = failure)
                if (associatedAddress != null &&
                    !associatedAddress.equals(address, ignoreCase = true)
                ) {
                    adoptAssociatedDevice(associatedAddress)
                }
            },
            onFailure = { message ->
                publishCarPresence(associated = false, message = message)
            },
        )
    }

    /** The address the app currently treats as the car, for the presence checks above. */
    private fun selectedCarAddress(): String? =
        app.controller.state.value.settings.selectedCarBluetoothAddress

    /** Publishes the association state the car section renders, with its caption. */
    private fun publishCarPresence(
        associated: Boolean,
        message: String? = null,
        requesting: Boolean = false,
    ) {
        app.controller.updateCarDevicePresence(
            supported = CarPresence.isSupported,
            associated = associated,
            message = message,
            requesting = requesting,
        )
    }

    private fun startPresenceWatchdog() {
        presenceWatchdogTask?.let(presenceWatchdog::removeCallbacks)
        val task = Runnable {
            if (app.controller.state.value.carDevicePresence.requesting) {
                publishCarPresence(
                    associated = CarPresence.isAssociated(this, selectedCarAddress()),
                    message = "Android가 기기 연결 창을 열지 않았습니다. 다시 시도해 주세요",
                )
            }
        }
        presenceWatchdogTask = task
        presenceWatchdog.postDelayed(task, PRESENCE_TIMEOUT_MILLIS)
    }

    /**
     * Aligns the app's car selection with the device the system associated.
     *
     * The chooser can return another device than the row had selected (the filter found nothing, so
     * the driver picked the car from the full list). Observing that address while the settings still
     * named the old one would leave the row showing "연결 허용" after a successful association.
     */
    private fun adoptAssociatedDevice(address: String) {
        val device = app.controller.state.value.carBluetoothDevices
            .firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?: BondedBluetoothDevice(name = null, address = address)
        app.appScope.launch {
            app.controller.selectCarBluetoothDevice(device)
            refreshCarPresence()
        }
    }

    /** Opens the system battery-optimization list so the driver can exempt this app. */
    override fun openBatteryOptimizationSettings() {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(intent) }.onFailure {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    ),
                )
            }
        }
    }

    /**
     * Asks the platform to exempt this app from battery optimization, directly.
     *
     * The old row only opened the list and left the driver to find the app in it, which is why the
     * exemption stayed off and an OEM kill could end a drive. `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
     * shows the one dialog that grants it; when the platform refuses that intent (some OEM builds do),
     * the list is opened instead so the manual path is still one tap away.
     */
    override fun requestBatteryOptimizationExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.fromParts("package", packageName, null))
        val shown = runCatching { startActivity(direct) }.isSuccess
        if (!shown) openBatteryOptimizationSettings()
    }

    /**
     * Reads what decides whether a screen-off drive survives: the battery exemption and the background
     * location grant.
     *
     * Both are granted outside the app and can be revoked while it is not looking, so they are re-read on
     * every visible start and pushed into state rather than polled. The 12/13 drive had both of them and
     * still stopped, which is exactly why the row shows the two answers instead of claiming they are the
     * explanation; a missing one is a fact the driver can act on, a granted one is a fact that rules the
     * setting out.
     */
    private fun refreshDriveHealth() {
        val power = getSystemService(PowerManager::class.java)
        val exempt = runCatching { power?.isIgnoringBatteryOptimizations(packageName) }.getOrNull()
        val backgroundLocation = runCatching {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrNull()
        app.controller.updateBatteryOptimizationExemption(exempt, backgroundLocation)
        app.diagEvents.record("health:read", "battery=$exempt backgroundLocation=$backgroundLocation")
    }

    override fun shareSession(sessionId: String) {
        app.appScope.launch {
            app.controller.exportJson(sessionId)?.let { json ->
                ShareLog.share(this@MainActivity, json, sessionId)
            }
        }
    }

    override fun shareProbe(fileName: String, json: String) {
        ShareLog.shareProbe(this, json, fileName)
    }

    /**
     * Writes the sessions a held retention pass would delete into one ZIP and opens the share sheet.
     *
     * The files are zipped straight out of `files/drive-logs/` into `cache/share/`, so the driver can
     * put them somewhere safe before the pass runs; the chooser is the only way out of the app, and a
     * share that nobody completes leaves the sessions where they were.
     */
    override fun shareRetentionBackup() {
        app.appScope.launch {
            val directory = File(cacheDir, "share").apply { mkdirs() }
            val name = "grr-drive-logs-backup-${System.currentTimeMillis()}.zip"
            val archive = File(directory, name)
            val count = app.controller.exportPendingRetention(archive.absolutePath)
            if (count > 0) {
                ShareLog.shareArchive(this@MainActivity, archive, count)
            } else {
                app.controller.postMessage("내보낼 로그가 없습니다")
            }
        }
    }

    /**
     * Re-reads the association of the selected car and keeps the OS subscription running.
     *
     * Called on every visible start: an association made in an earlier session (or in the system
     * settings) still needs [CarPresence.startObserving] after a reboot or an app update.
     */
    private fun refreshCarPresence() {
        val address = app.controller.state.value.settings.selectedCarBluetoothAddress
        val supported = CarPresence.isSupported
        val associated = CarPresence.isAssociated(this, address)
        val message = if (supported && associated && address != null) {
            CarPresence.startObserving(this, address)
        } else {
            null
        }
        app.controller.updateCarDevicePresence(
            supported = supported,
            associated = associated && message == null,
            message = message,
        )
    }

    private companion object {
        /** How long the row waits for the platform's chooser before it reports that it did not open. */
        const val PRESENCE_TIMEOUT_MILLIS = 8_000L
    }

    private fun requestMissingPermissions() {
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
