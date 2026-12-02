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
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.summary
import com.easternkite.grrdrivelog.recording.DriveSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.core.Koin
import run.thespot.weft.navigation.WeftNavController
import run.thespot.weft.navigation.WeftNavEntry
import run.thespot.weft.navigation.WeftNavHost

/** Registers the home and session-detail destinations owned by this feature. */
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
}

/**
 * Koin-backed Navigation 3 host. The host itself cannot run in a preview because it renders
 * NavDisplay; each feature screen is previewed with fixed state on its own.
 */
// WEFT_MISSING_COMPOSE_PREVIEW: the Koin-backed Navigation 3 host renders NavDisplay and cannot run in a preview; each screen is previewed on its own
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
public fun GrrApp(koin: Koin, offsetMillis: Long, hostActions: GrrHostActions) {
    val entries = remember(koin) { koin.getAll<WeftNavEntry>() }
    val controller = remember(koin) { koin.get<WeftNavController>() }

    GrrTheme {
        CompositionLocalProvider(
            LocalGrrHostActions provides hostActions,
            LocalUtcOffsetMillis provides offsetMillis,
        ) {
            WeftNavHost(entries = entries, startRoute = HomeRoute, controller = controller)
        }
    }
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
    onRequestBluetoothPermission = { host.requestBluetoothPermission() },
    onOpenSession = { id -> navigator.push(SessionDetailRoute(id)) },
    onCloseSession = { navigator.pop() },
    onShareSession = { id -> host.shareSession(id) },
    onDeleteSession = { id ->
        scope.launch {
            controller.deleteSession(id)
            navigator.pop()
        }
    },
    onRefresh = { scope.launch { controller.refreshSessions() } },
    onDismissMessage = { controller.clearMessage() },
)
