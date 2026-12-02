package com.easternkite.grrdrivelog.android

import android.app.Application
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.recording.AndroidCarLinkSource
import com.easternkite.grrdrivelog.recording.CarLinkEvent
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.DriveRecorder
import com.easternkite.grrdrivelog.recording.DriveSessionController
import com.easternkite.grrdrivelog.recording.FileDriveLogStore
import com.easternkite.grrdrivelog.recording.RecorderSettings
import com.easternkite.grrdrivelog.recording.RecorderSettingsStore
import com.easternkite.grrdrivelog.recording.SharedPreferencesSettingsStore
import com.easternkite.grrdrivelog.recording.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koin.dsl.module
import org.koin.core.context.startKoin
import run.thespot.weft.bluetooth.Bluetooth
import run.thespot.weft.bluetooth.BluetoothPlugin
import run.thespot.weft.bluetooth.initializeWeftBluetooth
import run.thespot.weft.core.Weft
import run.thespot.weft.live.AndroidLiveActivityPlatform
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.live.WeftLive
import run.thespot.weft.sensor.gps.Gps
import run.thespot.weft.sensor.gps.GpsPlugin
import run.thespot.weft.sensor.gps.initializeWeftGps

/**
 * Composition root: builds the Weft runtime, the recording graph, and the single session controller
 * the Activity and the foreground service share.
 *
 * The graph lives here rather than in a ViewModel so a Bluetooth broadcast that wakes the process can
 * start a session before any screen exists. Koin owns the wiring; Compose reads plain state flows.
 */
class GrrApplication : Application() {
    lateinit var appScope: CoroutineScope
        private set
    lateinit var controller: DriveSessionController
        private set
    lateinit var carLinkSource: AndroidCarLinkSource
        private set
    lateinit var store: DriveLogStore
        private set

    private val settings = MutableStateFlow(RecorderSettings())

    override fun onCreate() {
        super.onCreate()
        val livePlatform = AndroidLiveActivityPlatform(
            context = this,
            channelId = "grr_drive_live",
            channelName = "주행 기록 실시간 상태",
            smallIconResId = android.R.drawable.ic_menu_mylocation,
            requestPromotedOngoing = true,
        )
        initializeWeftGps(this)
        initializeWeftBluetooth(this)

        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // A Bluetooth broadcast can reach CarLinkReceiver before the controller's coroutine has loaded
        // the settings. Seed the flow synchronously so the first event is matched against the stored
        // car selection instead of being dropped.
        val settingsStore = SharedPreferencesSettingsStore(this)
        settings.value = settingsStore.loadNow()
        val module = module {
            single<TimeSource> { TimeSource { System.currentTimeMillis() } }
            single<DriveLogStore> { FileDriveLogStore(this@GrrApplication) }
            single<RecorderSettingsStore> { settingsStore }
            single {
                Weft {
                    install(Gps)
                    install(Bluetooth)
                    install(WeftLive) { platform = livePlatform }
                }
            }
            single<GpsPlugin> { get<Weft>().get(GpsPlugin::class) }
            single<BluetoothPlugin> { get<Weft>().get(BluetoothPlugin::class) }
            single<LiveActivityPlugin> { get<Weft>().get(LiveActivityPlugin::class) }
            single {
                DriveRecorder(
                    gps = get<GpsPlugin>(),
                    store = get<DriveLogStore>(),
                    scope = appScope,
                    time = get<TimeSource>(),
                    settings = { settings.value },
                )
            }
            single {
                AndroidCarLinkSource(
                    this@GrrApplication,
                    get<BluetoothPlugin>(),
                    appScope,
                    selection = { settings.value },
                )
            }
            single {
                DriveSessionController(
                    recorder = get<DriveRecorder>(),
                    carLink = get<AndroidCarLinkSource>(),
                    settingsStore = get<RecorderSettingsStore>(),
                    store = get<DriveLogStore>(),
                    scope = appScope,
                    time = get<TimeSource>(),
                    carBluetooth = get<AndroidCarLinkSource>(),
                    liveActivity = get<LiveActivityPlugin>(),
                )
            }
        }
        val koin = startKoin { modules(module) }.koin
        store = koin.get<DriveLogStore>()
        carLinkSource = koin.get<AndroidCarLinkSource>()
        controller = koin.get<DriveSessionController>()

        appScope.launch {
            controller.state.collect { state -> settings.value = state.settings }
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
