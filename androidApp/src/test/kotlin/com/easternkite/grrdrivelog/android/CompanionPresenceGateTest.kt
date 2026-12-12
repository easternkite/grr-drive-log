package com.easternkite.grrdrivelog.android

import android.content.Intent
import com.easternkite.grrdrivelog.recording.BondedBluetoothDevice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * The presence callback's gate: whether the car that appeared may start the recording service.
 *
 * `CompanionDeviceManager` can hold an association for a car that is no longer the driver's — a new
 * head unit, or the wireless Android Auto dongle the chooser offered — and the callback then wakes the
 * app, starts a foreground service and posts a "waiting for the car" notification for a car that is
 * not there. v0.2.24 added the address check; this file pins both directions of it on the real
 * application, because the check sits between a platform callback and a service start and neither half
 * is reachable from a pure function alone.
 *
 * The service start is observed through Robolectric's shadow of the started intents: the gate's whole
 * job is whether that start happens, so asserting on anything else would test the branch, not the
 * effect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = GrrApplication::class)
class CompanionPresenceGateTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    private fun app(): GrrApplication = RuntimeEnvironment.getApplication() as GrrApplication

    private fun nextServiceStart(app: GrrApplication): Intent? =
        Shadows.shadowOf(app).peekNextStartedService()

    private fun clearServiceStarts(app: GrrApplication) {
        val shadow = Shadows.shadowOf(app)
        while (shadow.peekNextStartedService() != null) {
            shadow.getNextStartedService()
        }
    }

    /**
     * Saves [address] as the driver's car through the controller, which is the path a picker tap takes:
     * it persists the choice and republishes the settings the car-link source reads on every callback.
     */
    private fun selectCar(app: GrrApplication, address: String?, name: String? = null) {
        awaitInitialized(app)
        runBlocking {
            app.controller.selectCarBluetoothDevice(
                address?.let { BondedBluetoothDevice(name = name, address = it) },
            )
        }
        awaitSelection(app, address)
    }

    /** A selection that carries a name but no MAC: the shape the app cannot check an address against. */
    private fun selectNameOnly(app: GrrApplication, name: String) {
        awaitInitialized(app)
        val holder = app.koin.get<RecorderSettingsHolder>()
        holder.update(
            holder.current.copy(
                selectedCarBluetoothAddress = null,
                selectedCarBluetoothName = name,
            ),
        )
        awaitSelection(app, null)
    }

    private fun awaitInitialized(app: GrrApplication) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!app.controller.state.value.initialized && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
    }

    private fun awaitSelection(app: GrrApplication, address: String?) {
        val holder = app.koin.get<RecorderSettingsHolder>()
        val deadline = System.currentTimeMillis() + 10_000L
        while (holder.current.selectedCarBluetoothAddress != address && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertEquals(
            "the car-link source never saw the saved selection",
            address,
            holder.current.selectedCarBluetoothAddress,
        )
    }

    @Test
    fun aPresenceForTheSelectedCarStartsIt() {
        val app = app()
        selectCar(app, "AA:BB:CC:DD:EE:FF")
        clearServiceStarts(app)

        app.onCompanionDeviceAppeared("aa:bb:cc:dd:ee:ff")

        val start = nextServiceStart(app)
        assertNotNull("the selected car did not start the service", start)
        assertEquals(DriveSessionService::class.java.name, start?.component?.className)
        // The car-link action is what asks for the `connectedDevice` foreground type; a plain start is
        // the v0.2.23 hotfix undone, and Android 14+ refuses it from the background.
        assertEquals(CAR_LINK_ACTION, start?.action)
    }

    @Test
    fun aPresenceForAnotherCarDoesNotStartTheService() {
        val app = app()
        selectCar(app, "AA:BB:CC:DD:EE:FF")
        clearServiceStarts(app)

        // The dongle, or the previous head unit: an association that outlived the car.
        app.onCompanionDeviceAppeared("11:22:33:44:55:66")

        assertNull(
            "a presence for another car started a foreground service",
            nextServiceStart(app),
        )
    }

    @Test
    fun aPresenceWithoutAnAddressIsLetThrough() {
        val app = app()
        selectCar(app, "AA:BB:CC:DD:EE:FF")
        clearServiceStarts(app)

        // A callback that names no device cannot be refused for not naming itself; the profile probe
        // that runs right after it decides what the link really is.
        app.onCompanionDeviceAppeared(null)

        assertNotNull(nextServiceStart(app))
    }

    @Test
    fun aNameOnlySelectionLetsAnyAddressThrough() {
        val app = app()
        selectNameOnly(app, "GRANDEUR")
        clearServiceStarts(app)

        // Nothing to compare the MAC with, so the gate opens and the probe decides.
        app.onCompanionDeviceAppeared("11:22:33:44:55:66")

        assertNotNull(nextServiceStart(app))
    }

    @Test
    fun changingTheCarStopsTheOldOneFromStarting() {
        val app = app()
        selectCar(app, "AA:BB:CC:DD:EE:FF", name = "GRANDEUR")
        clearServiceStarts(app)
        app.onCompanionDeviceAppeared("AA:BB:CC:DD:EE:FF")
        assertNotNull("the car it was paired with must still start it", nextServiceStart(app))

        // The driver picks a new car in the same process: the gate reads the saved selection on every
        // callback, so the old association stops opening it.
        clearServiceStarts(app)
        selectCar(app, "11:22:33:44:55:66", name = "SPORTAGE")
        app.onCompanionDeviceAppeared("AA:BB:CC:DD:EE:FF")

        assertNull("the previous car still starts the service after the selection changed", nextServiceStart(app))
    }

    /**
     * The gate only decides the start. The re-read below it runs either way, and that is the half that
     * repairs a stale state: a presence callback also fires for a car that is merely nearby, and the
     * profile answer is what cancels a grace stop or ends a drive the association no longer reflects.
     * It runs inside `appScope`, out of reach of a spy, so the source counts the calls it served.
     */
    @Test
    fun aPresenceForAnotherCarStillRechecksTheProfiles() {
        val app = app()
        selectCar(app, "AA:BB:CC:DD:EE:FF")
        clearServiceStarts(app)
        val before = app.carLinkSource.confirmConnectedCallCount

        // The dongle, or the previous head unit: refused a start, but not refused the re-read.
        app.onCompanionDeviceAppeared("11:22:33:44:55:66")

        val deadline = System.currentTimeMillis() + 5_000L
        while (app.carLinkSource.confirmConnectedCallCount == before && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertEquals(
            "a refused presence must still re-read the profiles",
            before + 1,
            app.carLinkSource.confirmConnectedCallCount,
        )
        assertNull("a presence for another car started a foreground service", nextServiceStart(app))
    }

    private companion object {
        /** `DriveSessionService`'s private `ACTION_CAR_LINK`, mirrored so the gate's start is pinned. */
        const val CAR_LINK_ACTION: String = "com.easternkite.grrdrivelog.CAR_LINK"
    }
}
