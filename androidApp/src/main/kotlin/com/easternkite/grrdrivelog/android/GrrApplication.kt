package com.easternkite.grrdrivelog.android

import android.app.Application
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.home.grrHomeModule
import com.easternkite.grrdrivelog.recording.AndroidCarLinkSource
import com.easternkite.grrdrivelog.recording.CarLinkEvent
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.DriveSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.context.startKoin
import run.thespot.weft.bluetooth.initializeWeftBluetooth
import run.thespot.weft.sensor.gps.initializeWeftGps

/**
 * Composition root: starts Koin, then starts the car link and controller before any screen is needed.
 *
 * A Bluetooth broadcast can wake the process before any screen exists. Graph definitions live in
 * [GrrAppModule], and Koin owns the wiring while Compose reads plain state flows.
 */
class GrrApplication : Application() {
    public lateinit var koin: Koin
        private set
    lateinit var appScope: CoroutineScope
        private set
    lateinit var controller: DriveSessionController
        private set
    lateinit var carLinkSource: AndroidCarLinkSource
        private set
    lateinit var store: DriveLogStore
        private set

    override fun onCreate() {
        super.onCreate()
        initializeWeftGps(this)
        initializeWeftBluetooth(this)

        koin = startKoin {
            modules(
                platformModule(this@GrrApplication),
                GrrAppModule().module(),
                grrHomeModule(),
            )
        }.koin
        store = koin.get<DriveLogStore>()
        carLinkSource = koin.get<AndroidCarLinkSource>()
        controller = koin.get<DriveSessionController>()
        appScope = koin.get<CoroutineScope>()
        val settings = koin.get<RecorderSettingsHolder>()

        appScope.launch {
            controller.state.collect { state ->
                if (state.initialized) settings.update(state.settings)
            }
        }
        carLinkSource.start()
        controller.start()
    }

    /** Called by the manifest-declared [CarLinkReceiver] before any screen exists. */
    fun onSystemCarEvent(connected: Boolean, deviceName: String?, deviceAddress: String?) {
        carLinkSource.accept(
            CarLinkEvent(
                status = if (connected) CarLinkStatus.CONNECTED else CarLinkStatus.DISCONNECTED,
                deviceName = deviceName,
                deviceAddress = deviceAddress,
                source = "receiver",
                atMillis = System.currentTimeMillis(),
            ),
        )
    }
}
