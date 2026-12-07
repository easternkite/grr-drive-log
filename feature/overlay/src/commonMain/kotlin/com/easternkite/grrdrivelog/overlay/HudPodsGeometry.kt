package com.easternkite.grrdrivelog.overlay

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Axis-aligned rectangle in the 1920×1080 reference frame, 1 dp = 1 px at the renderer's
 * `Density(1f)`.
 */
@Immutable
public data class HudRect(
    public val left: Dp,
    public val top: Dp,
    public val width: Dp,
    public val height: Dp,
) {
    public val right: Dp get() = left + width
    public val bottom: Dp get() = top + height

    /** True when the two rectangles share any area (touching edges do not count). */
    public fun overlaps(other: HudRect): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/** A point in the 1920×1080 reference frame. */
@Immutable
public data class HudPoint(
    public val x: Dp,
    public val y: Dp,
)

/**
 * Absolute geometry of the twin-pod ("Option A") HUD, measured from the reference dashcam frame in
 * `grr-hud-research.md` §3.1.
 *
 * Every coordinate is authored in the 1920×1080 reference frame so the video renderer can place the
 * cards at exact pixels, and [HudReferenceFrame] scales the whole frame for smaller viewports such
 * as the 1080×608 in-app simulator. The wheel, instrument cluster and head unit areas below are
 * measured from the reference footage; [LeftPod] and [RightPod] stay clear of them, which is the
 * whole point of the layout.
 */
public object HudPodsGeometry {
    /** Brand line anchor: `GRR DRIVE LOG` at y 48, the session line under it. No card. */
    public val BrandAnchor: HudPoint = HudPoint(48.dp, 48.dp)

    /** Left pod: speed/RPM arc, pedal bars and steering wheel, bottom-left over the dark door card. */
    public val LeftPod: HudRect = HudRect(48.dp, 632.dp, 576.dp, 384.dp)

    /** Speed/RPM arc inside [LeftPod] (292 dp, down from the 320 dp corner arc). */
    public val SpeedArc: HudRect = HudRect(88.dp, 652.dp, 292.dp, 292.dp)

    /**
     * The pedal column group (`ACC`/`BRK`) inside [LeftPod]: each column is centered on its 26 dp bar
     * and sized by its readout, which reads `100` — about 43 dp at `podsReadout` (24 sp monospace) —
     * at full scale. Reserving 96 dp for the pair plus their 8 dp gap keeps a full-scale readout 8 dp
     * clear of [SteeringWheel], which the old 62 dp bars-only rectangle did not.
     */
    public val PedalBars: HudRect = HudRect(392.dp, 700.dp, 96.dp, 176.dp)

    /** Steering wheel inside [LeftPod], above its angle readout. */
    public val SteeringWheel: HudRect = HudRect(496.dp, 656.dp, 116.dp, 116.dp)

    /** Centre of the pod footer (`1.02 km • 00:36`), horizontally centred in [LeftPod]. */
    public val LeftPodFooter: HudPoint = HudPoint(336.dp, 980.dp)

    /** Right pod: friction circle, load-transfer numbers and the route card, bottom-right. */
    public val RightPod: HudRect = HudRect(1296.dp, 800.dp, 576.dp, 232.dp)

    /** 204 dp g-g friction circle inside [RightPod]. */
    public val GForceCircle: HudRect = HudRect(1316.dp, 812.dp, 204.dp, 204.dp)

    /** Numeric column (`+0.79`, `-0.24`, `PEAK 0.84 g`) between the circle and the map. */
    public val GForceReadouts: HudRect = HudRect(1532.dp, 812.dp, 118.dp, 204.dp)

    /** Route card with the north-up track over the map backdrop. */
    public val RouteCard: HudRect = HudRect(1660.dp, 812.dp, 200.dp, 204.dp)

    /** The steering wheel, hands and instrument cluster: cards must stay out of this area. */
    public val WheelSafeArea: HudRect = HudRect(600.dp, 500.dp, 690.dp, 580.dp)

    /** Digital instrument cluster behind the wheel (x 716–1149, y 600–899 in the reference frame). */
    public val InstrumentCluster: HudRect = HudRect(716.dp, 600.dp, 433.dp, 299.dp)

    /** Centre head unit (8-inch navigation screen, x 1338–1692, y 598–792). */
    public val HeadUnit: HudRect = HudRect(1338.dp, 598.dp, 354.dp, 194.dp)
}
