package com.easternkite.grrdrivelog.home

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.recording.DriveSessionController
import org.koin.core.annotation.Factory
import run.thespot.weft.navigation.WeftNavController
import run.thespot.weft.navigation.WeftNavEntry
import run.thespot.weft.navigation.WeftNavRoute
import run.thespot.weft.navigation.weftNavRoute

/** Registers the home feature's routes and supplies their controller and store dependencies. */
@Factory(binds = [WeftNavEntry::class])
public class GrrNavEntry(
    private val controller: DriveSessionController,
    private val store: DriveLogStore,
    private val navigator: WeftNavController,
) : WeftNavEntry {
    override val routes: List<WeftNavRoute<out NavKey>> = listOf(
        weftNavRoute<HomeRoute>(),
        weftNavRoute<SessionDetailRoute>(),
        weftNavRoute<TelemetrySimulatorRoute>(),
    )

    override fun install(scope: EntryProviderScope<NavKey>): Unit {
        scope.grrEntry(controller = controller, store = store, navigator = navigator)
    }
}
