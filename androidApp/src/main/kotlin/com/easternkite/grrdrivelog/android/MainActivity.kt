package com.easternkite.grrdrivelog.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.home.GrrApp
import com.easternkite.grrdrivelog.home.GrrActions
import kotlinx.coroutines.launch
import java.util.TimeZone

/** The single screen host. Recording state lives in the application graph, not in the Activity. */
class MainActivity : ComponentActivity() {
    private val app: GrrApplication by lazy { application as GrrApplication }
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            app.controller.refreshCarBluetoothDevices()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestMissingPermissions()

        setContent {
            val scope = rememberCoroutineScope()
            val state by app.controller.state.collectAsState()
            var selectedId by remember { mutableStateOf<String?>(null) }
            var selectedLog by remember { mutableStateOf<DriveLog?>(null) }

            androidx.compose.runtime.LaunchedEffect(selectedId) {
                selectedLog = selectedId?.let { app.store.read(it) }
            }

            val offsetMillis = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()

            GrrApp(
                state = state,
                selectedSummary = state.sessions.firstOrNull { it.id == selectedId },
                selectedLog = selectedLog,
                offsetMillis = offsetMillis,
                actions = GrrActions(
                    onStart = {
                        requestMissingPermissions()
                        DriveSessionService.start(this)
                        app.controller.startManual()
                    },
                    onStop = {
                        scope.launch { app.controller.stopRecording() }
                    },
                    onToggleAutoStart = { enabled ->
                        scope.launch { app.controller.updateSettings { it.copy(autoStartOnCarBluetooth = enabled) } }
                    },
                    onToggleAutoStop = { enabled ->
                        scope.launch { app.controller.updateSettings { it.copy(autoStopOnCarDisconnect = enabled) } }
                    },
                    onSelectCarBluetooth = { device ->
                        scope.launch { app.controller.selectCarBluetoothDevice(device) }
                    },
                    onRefreshCarBluetooth = { app.controller.refreshCarBluetoothDevices() },
                    onRequestBluetoothPermission = { requestMissingPermissions() },
                    onOpenSession = { id -> selectedId = id },
                    onCloseSession = { selectedId = null },
                    onShareSession = { id ->
                        scope.launch {
                            app.controller.exportJson(id)?.let { json -> ShareLog.share(this@MainActivity, json, id) }
                        }
                    },
                    onDeleteSession = { id ->
                        scope.launch {
                            app.controller.deleteSession(id)
                            selectedId = null
                        }
                    },
                    onRefresh = { scope.launch { app.controller.refreshSessions() } },
                    onDismissMessage = { app.controller.clearMessage() },
                ),
            )
        }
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
