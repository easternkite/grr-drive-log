package com.easternkite.grrdrivelog.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
    }

    override fun onStop() {
        app.controller.setAppInForeground(false)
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
