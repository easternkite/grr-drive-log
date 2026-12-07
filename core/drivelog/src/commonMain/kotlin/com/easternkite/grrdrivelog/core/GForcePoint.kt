package com.easternkite.grrdrivelog.core

import kotlin.math.hypot

/**
 * One point of a g-g plot: [lateral] load transfer on the horizontal axis (positive in a right-hand
 * turn) and [longitudinal] load transfer on the vertical axis (positive while accelerating,
 * negative while braking), both in g.
 *
 * Kept separate from [GForces] because the overlay plots a *series* of these (the fading trail) as
 * well as the peak of the session, and a plotted point always carries both axes.
 */
public data class GForcePoint(
    public val lateral: Double,
    public val longitudinal: Double,
) {
    init {
        require(lateral.isFinite()) { "lateral g must be finite, got $lateral" }
        require(longitudinal.isFinite()) { "longitudinal g must be finite, got $longitudinal" }
    }

    /** Straight-line load magnitude `hypot(lateral, longitudinal)` in g. */
    public val magnitude: Double = hypot(lateral, longitudinal)
}
