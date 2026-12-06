package com.easternkite.grrdrivelog.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.home.GrrApp
import com.easternkite.grrdrivelog.home.GrrHostActions
import kotlinx.coroutines.launch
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
            val address = CarPresence.associationFromResult(this, result.data)
            if (result.resultCode == Activity.RESULT_OK && address != null) {
                val failure = CarPresence.startObserving(this, address)
                app.controller.updateCarDevicePresence(
                    supported = CarPresence.isSupported,
                    associated = failure == null,
                    message = failure,
                )
            } else if (result.resultCode != Activity.RESULT_OK) {
                app.controller.updateCarDevicePresence(
                    supported = CarPresence.isSupported,
                    associated = CarPresence.isAssociated(
                        this,
                        app.controller.state.value.settings.selectedCarBluetoothAddress,
                    ),
                    message = null,
                )
            }
        }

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
        val address = app.controller.state.value.settings.selectedCarBluetoothAddress
        if (address.isNullOrBlank()) {
            app.controller.updateCarDevicePresence(
                supported = CarPresence.isSupported,
                associated = false,
                message = "차량 블루투스 기기를 먼저 선택하세요",
            )
            return
        }
        if (!CarPresence.isSupported) {
            app.controller.updateCarDevicePresence(
                supported = false,
                associated = false,
                message = "이 Android 버전에서는 블루투스 알림으로 자동 기록합니다",
            )
            return
        }
        CarPresence.requestAssociation(
            context = this,
            onChooser = { intentSender: IntentSender ->
                companionChooser.launch(IntentSenderRequest.Builder(intentSender).build())
            },
            onFailure = { message ->
                app.controller.updateCarDevicePresence(
                    supported = true,
                    associated = false,
                    message = message,
                )
            },
        )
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
