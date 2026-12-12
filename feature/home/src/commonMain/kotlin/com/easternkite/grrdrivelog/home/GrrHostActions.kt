package com.easternkite.grrdrivelog.home

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Android-only permission requests, foreground-service startup, and JSON sharing are exposed as
 * host actions so the feature knows only this interface and screens can receive it through a
 * CompositionLocal. Previews use no-op actions and a zero UTC offset.
 */
public interface GrrHostActions {
    public fun startRecording()
    public fun requestBluetoothPermission()
    public fun shareSession(sessionId: String)
    public fun shareProbe(fileName: String, json: String)

    /** Zips the sessions a held retention pass would delete and opens the share sheet. */
    public fun shareRetentionBackup()

    /** Associates the selected car with the OS so Android can wake the app in the background. */
    public fun requestCarDeviceAccess()

    /** Opens the system battery-optimization list so the driver can exempt this app. */
    public fun openBatteryOptimizationSettings()

    /** Asks the platform to exempt this app from battery optimization in one system dialog. */
    public fun requestBatteryOptimizationExemption()
}

/** Host actions for previews and other contexts without Android behavior. */
public object NoOpGrrHostActions : GrrHostActions {
    override fun startRecording(): Unit = Unit

    override fun requestBluetoothPermission(): Unit = Unit

    override fun shareSession(sessionId: String): Unit = Unit

    override fun shareProbe(fileName: String, json: String): Unit = Unit

    override fun shareRetentionBackup(): Unit = Unit

    override fun requestCarDeviceAccess(): Unit = Unit

    override fun openBatteryOptimizationSettings(): Unit = Unit

    override fun requestBatteryOptimizationExemption(): Unit = Unit
}

/** Host-specific actions available to the feature screens. */
public val LocalGrrHostActions: ProvidableCompositionLocal<GrrHostActions> =
    staticCompositionLocalOf { NoOpGrrHostActions }

/** Current device UTC offset, with zero as the deterministic preview default. */
public val LocalUtcOffsetMillis: ProvidableCompositionLocal<Long> =
    staticCompositionLocalOf { 0L }
