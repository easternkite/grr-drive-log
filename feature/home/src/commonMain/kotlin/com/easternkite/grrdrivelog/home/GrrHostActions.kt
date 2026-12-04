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
}

/** Host actions for previews and other contexts without Android behavior. */
public object NoOpGrrHostActions : GrrHostActions {
    override fun startRecording(): Unit = Unit

    override fun requestBluetoothPermission(): Unit = Unit

    override fun shareSession(sessionId: String): Unit = Unit

    override fun shareProbe(fileName: String, json: String): Unit = Unit
}

/** Host-specific actions available to the feature screens. */
public val LocalGrrHostActions: ProvidableCompositionLocal<GrrHostActions> =
    staticCompositionLocalOf { NoOpGrrHostActions }

/** Current device UTC offset, with zero as the deterministic preview default. */
public val LocalUtcOffsetMillis: ProvidableCompositionLocal<Long> =
    staticCompositionLocalOf { 0L }
