package com.easternkite.grrdrivelog.home

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Route for the recording home screen. */
@Serializable
public data object HomeRoute : NavKey

/** Route for a stored session detail screen. */
@Serializable
public data class SessionDetailRoute(public val sessionId: String) : NavKey

/** Route for the HUD overlay and virtual exhaust simulator screen. */
@Serializable
public data object TelemetrySimulatorRoute : NavKey
