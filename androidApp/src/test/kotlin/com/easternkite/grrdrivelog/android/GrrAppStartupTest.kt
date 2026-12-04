package com.easternkite.grrdrivelog.android

import androidx.navigation3.runtime.NavKey
import com.easternkite.grrdrivelog.home.HomeRoute
import com.easternkite.grrdrivelog.home.SessionDetailRoute
import com.easternkite.grrdrivelog.home.TelemetrySimulatorRoute
import kotlinx.serialization.ExperimentalSerializationApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.koin.core.context.stopKoin
import run.thespot.weft.bluetooth.BluetoothPlugin
import run.thespot.weft.core.designsystem.WeftDesignSystem
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.navigation.weftNavConfiguration
import run.thespot.weft.sensor.gps.GpsPlugin

/**
 * Reproduces the v0.2.0 application-startup crash caused by a missing Weft capability.
 * Koin keeps one definition per primary type and qualifier, so repeated `WeftContribution` bindings
 * silently dropped earlier plugins and led to `MissingWeftPluginException` during startup.
 * This test exercises `GrrApplication.onCreate()` and guards against that regression.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = GrrApplication::class)
class GrrAppStartupTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun applicationStartupResolvesTheWholeGraph() {
        val app = RuntimeEnvironment.getApplication() as GrrApplication

        assertNotNull("Koin should be initialized by GrrApplication.onCreate()", app.koin)
        assertNotNull("The Weft runtime should resolve from Koin", app.weft)
        assertNotNull("The navigation controller should resolve from Koin", app.navController)
        assertNotNull("The drive-log store should resolve from Koin", app.store)
        assertNotNull("The drive session controller should resolve from Koin", app.controller)
        assertNotNull("The Android car-link source should resolve from Koin", app.carLinkSource)
        assertNotNull("The application coroutine scope should resolve from Koin", app.appScope)

        val contributionMessage =
            "A capability contribution was dropped from the Koin graph; check that every " +
                "WeftContribution has its own primary type"
        assertNotNull(contributionMessage, app.weft.get(GpsPlugin::class))
        assertNotNull(contributionMessage, app.weft.get(BluetoothPlugin::class))
        assertNotNull(contributionMessage, app.weft.get(LiveActivityPlugin::class))
        assertNotNull(contributionMessage, app.weft.get(WeftDesignSystem::class))

        assertEquals("Exactly one feature navigation entry should be registered", 1, app.navEntries.size)
        val routes = app.navEntries.single().routes
        assertEquals("The feature entry should register exactly three routes", 3, routes.size)
        assertEquals(
            "The feature entry should register home, session-detail and simulator routes",
            setOf(HomeRoute::class, SessionDetailRoute::class, TelemetrySimulatorRoute::class),
            routes.map { it.keyClass }.toSet(),
        )

        val serializers = weftNavConfiguration(app.navEntries).serializersModule
        assertNotNull(
            "The home route serializer should be registered for saved state",
            serializers.getPolymorphic(NavKey::class, HomeRoute),
        )
        assertNotNull(
            "The session-detail route serializer should be registered for saved state",
            serializers.getPolymorphic(NavKey::class, SessionDetailRoute("startup-test")),
        )
        assertNotNull(
            "The simulator route serializer should be registered for saved state",
            serializers.getPolymorphic(NavKey::class, TelemetrySimulatorRoute),
        )
    }
}
