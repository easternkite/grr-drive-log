package com.easternkite.grrdrivelog.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.summary
import com.easternkite.grrdrivelog.recording.DriveSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import run.thespot.weft.core.Weft
import run.thespot.weft.core.WeftApp
import run.thespot.weft.navigation.WeftNavController
import run.thespot.weft.navigation.WeftNavEntry
import run.thespot.weft.navigation.WeftNavHost
import run.thespot.weft.navigation.WeftNavRoute
import run.thespot.weft.navigation.weftNavRoute

/** Registers the home, session-detail and HUD simulator destinations owned by this feature. */
public fun EntryProviderScope<NavKey>.grrEntry(
    controller: DriveSessionController,
    store: DriveLogStore,
    navigator: WeftNavController,
) {
    addEntryProvider(clazz = HomeRoute::class, metadata = emptyMap()) { _: HomeRoute ->
        val state by controller.state.collectAsState()
        val scope = rememberCoroutineScope()
        val host = LocalGrrHostActions.current
        val actions = remember(controller, navigator, host, scope) {
            grrActions(controller, navigator, host, scope)
        }

        HomeScreen(
            state = state,
            offsetMillis = LocalUtcOffsetMillis.current,
            actions = actions,
        )
    }
    addEntryProvider(clazz = SessionDetailRoute::class, metadata = emptyMap()) { route: SessionDetailRoute ->
        val state by controller.state.collectAsState()
        val scope = rememberCoroutineScope()
        val host = LocalGrrHostActions.current
        val actions = remember(controller, navigator, host, scope) {
            grrActions(controller, navigator, host, scope)
        }
        val log by produceState<DriveLog?>(null, route.sessionId) {
            value = store.read(route.sessionId)
        }
        val summary = state.sessions.firstOrNull { it.id == route.sessionId } ?: log?.summary()

        if (summary == null) {
            if (state.initialized) {
                LaunchedEffect(route.sessionId) {
                    navigator.pop()
                }
            }
            // Keep the destination blank until the session list and stored log have loaded.
            Box(Modifier.fillMaxSize())
        } else {
            SessionDetailScreen(
                summary = summary,
                log = log,
                offsetMillis = LocalUtcOffsetMillis.current,
                actions = actions,
            )
        }
    }
    addEntryProvider(clazz = TelemetrySimulatorRoute::class, metadata = emptyMap()) { _: TelemetrySimulatorRoute ->
        val state by controller.state.collectAsState()
        val scope = rememberCoroutineScope()
        val host = LocalGrrHostActions.current
        val actions = remember(controller, navigator, host, scope) {
            grrActions(controller, navigator, host, scope)
        }

        TelemetrySimulatorScreen(
            state = state,
            actions = actions,
        )
    }
}

/** The app host applies Weft's installed theme and renders the entries supplied by the app shell. */
@Composable
public fun GrrApp(
    weft: Weft,
    entries: List<WeftNavEntry>,
    controller: WeftNavController,
    offsetMillis: Long,
    hostActions: GrrHostActions,
) {
    WeftApp(weft) {
        CompositionLocalProvider(
            LocalGrrHostActions provides hostActions,
            LocalUtcOffsetMillis provides offsetMillis,
        ) {
            WeftNavHost(entries = entries, startRoute = HomeRoute, controller = controller)
        }
    }
}

private object PreviewHomeNavEntry : WeftNavEntry {
    override val routes: List<WeftNavRoute<out NavKey>> = listOf(weftNavRoute<HomeRoute>())

    override fun install(scope: EntryProviderScope<NavKey>): Unit {
        scope.addEntryProvider(clazz = HomeRoute::class, metadata = emptyMap()) { _: HomeRoute ->
            Box(Modifier.fillMaxSize())
        }
    }
}

@Preview(name = "GrrApp · 내비게이션 호스트", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
private fun GrrAppPreview() {
    // GrrApp applies the runtime's theme itself, so the preview hands it the same fake runtime.
    GrrApp(
        weft = previewWeft,
        entries = listOf(PreviewHomeNavEntry),
        controller = GrrNavigator(),
        offsetMillis = 9L * 60L * 60L * 1000L,
        hostActions = NoOpGrrHostActions,
    )
}

private fun grrActions(
    controller: DriveSessionController,
    navigator: WeftNavController,
    host: GrrHostActions,
    scope: CoroutineScope,
): GrrActions = GrrActions(
    onStart = { host.startRecording() },
    onStop = { scope.launch { controller.stopRecording() } },
    onToggleAutoStart = { enabled ->
        scope.launch { controller.updateSettings { it.copy(autoStartOnCarBluetooth = enabled) } }
    },
    onToggleAutoStop = { enabled ->
        scope.launch { controller.updateSettings { it.copy(autoStopOnCarDisconnect = enabled) } }
    },
    onSelectCarBluetooth = { device ->
        scope.launch { controller.selectCarBluetoothDevice(device) }
    },
    onRefreshCarBluetooth = { controller.refreshCarBluetoothDevices() },
    onRequestCarDeviceAccess = { host.requestCarDeviceAccess() },
    onOpenBatteryOptimization = { host.openBatteryOptimizationSettings() },
    onRequestBatteryExemption = { host.requestBatteryOptimizationExemption() },
    onRequestBluetoothPermission = { host.requestBluetoothPermission() },
    onToggleObdTelemetry = { enabled -> scope.launch { controller.setObdTelemetryEnabled(enabled) } },
    onRefreshObdAdapters = { controller.scanObdAdapters() },
    onSelectObdAdapter = { device -> scope.launch { controller.selectObdAdapter(device) } },
    onConnectObd = { scope.launch { controller.connectObdAdapter() } },
    onDisconnectObd = { scope.launch { controller.disconnectObdAdapter() } },
    onOpenSession = { id -> navigator.push(SessionDetailRoute(id)) },
    onCloseSession = { navigator.pop() },
    onShareSession = { id -> host.shareSession(id) },
    onRunUdsProbe = { controller.runUdsProbe() },
    onShareUdsProbe = {
        controller.state.value.udsProbe.let { probe ->
            probe.reportJson?.let { json ->
                host.shareProbe(probe.reportFileName ?: "uds-probe.json", json)
            }
        }
    },
    onCaptureUdsDiffBaseline = { controller.captureUdsDiffBaseline() },
    onCaptureUdsDiffAction = { controller.captureUdsDiffAction() },
    onShareUdsDiff = {
        controller.state.value.udsDiff.let { diff ->
            diff.reportJson?.let { json ->
                host.shareProbe(diff.reportFileName ?: "uds-diff.json", json)
            }
        }
    },
    onToggleSaveStationary = { enabled ->
        scope.launch { controller.updateSettings { it.copy(saveStationarySessions = enabled) } }
    },
    onToggleSyncSlate = { enabled ->
        scope.launch { controller.setSyncSlateEnabled(enabled) }
    },
    onToggleExhaustSound = { enabled ->
        scope.launch { controller.setExhaustSoundEnabled(enabled) }
    },
    onSelectExhaustPreset = { preset ->
        scope.launch { controller.selectExhaustPreset(preset) }
    },
    onPlayExhaustTest = { controller.playExhaustTestSweep() },
    onOpenSimulator = { navigator.push(TelemetrySimulatorRoute) },
    onCloseSimulator = { navigator.pop() },
    onSimulatorExhaustToggle = { enabled ->
        if (enabled) {
            controller.startSimulatorExhaust(controller.state.value.exhaust.preset)
        } else {
            controller.stopSimulatorExhaust()
        }
    },
    onSimulatorPresetSelected = { preset ->
        scope.launch { controller.selectSimulatorPreset(preset) }
    },
    onSimulatorTelemetry = { rpm, throttle ->
        controller.updateSimulatorTelemetry(rpm, throttle)
    },
    onSimulatorStop = { controller.stopSimulatorExhaust() },
    onDeleteSession = { id ->
        scope.launch {
            controller.deleteSession(id)
            navigator.pop()
        }
    },
    onApproveRetention = { scope.launch { controller.approveRetention() } },
    onDismissRetention = { controller.dismissRetentionNotice() },
    onExportRetentionBackup = { host.shareRetentionBackup() },
    onRefresh = { scope.launch { controller.refreshSessions() } },
    onDismissMessage = { controller.clearMessage() },
)
