package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Semantic colour tokens for the video and in-app drive HUD.
 *
 * This contract is a **projection** of the Weft / `DESIGN.md` semantic roles, not a second design
 * system. Because `run.thespot.weft:weft-core` publishes no JVM Desktop target, desktop rendering
 * consumes [OverlayHudDefaults.theme] directly while the Android app projects its live
 * `LocalWeftTheme.current` onto this contract via `OverlayHudTheme.fromWeft(...)`.
 */
@Immutable
public data class OverlayHudColors(
    /** Card fill behind the gauges — translucent cockpit black over video (`DESIGN.md` `surface-variant`). */
    public val surface: Color,
    /** Twin-pod card fill — one step more translucent than [surface] so the road behind reads through while the gauge readouts stay legible. */
    public val podSurface: Color,
    /** 1 dp card border (`DESIGN.md` `outline`). */
    public val surfaceStroke: Color,
    /** Primary readout text (`DESIGN.md` `on-surface`). */
    public val text: Color,
    /** Labels and units (`DESIGN.md` `on-surface-variant`). */
    public val textDim: Color,
    /** Arc sweep, travelled route and current-position dot (`DESIGN.md` `primary`). */
    public val accent: Color,
    /** Bottom end of the accelerator bar gradient (`DESIGN.md` `primary`). */
    public val acceleratorLow: Color,
    /** Top end of the accelerator bar gradient and start marker (`DESIGN.md` `success`). */
    public val acceleratorHigh: Color,
    /** Brake bar fill and tachometer redline (`DESIGN.md` `error`). */
    public val brake: Color,
    /** Untravelled route line (`DESIGN.md` `on-surface-variant` dimmed). */
    public val routeDim: Color,
    /** Road still ahead of the car on the chase camera — bright cyan, the HUD's one guiding line. */
    public val routeAhead: Color,
    /** Mini-map reference grid (`DESIGN.md` `outline` subtle). */
    public val grid: Color,
    /** Gauge tracks and pedal bar tracks (`DESIGN.md` `outline`). */
    public val tube: Color,
)

/**
 * Semantic typography roles for the drive HUD, projecting `DESIGN.md`'s display/title/label/caption
 * scale with tabular figures (`tnum`) so ticking digits never jitter horizontally.
 */
@Immutable
public data class OverlayHudTypography(
    /** Hero speed readout (`DESIGN.md` `display` + `tnum`). */
    public val hero: TextStyle,
    /** Secondary numeric readouts: RPM, steering angle, pedal percentages (`DESIGN.md` `title` + `tnum`). */
    public val readout: TextStyle,
    /** Twin-pod load-transfer pair (`+0.79` / `-0.24`) — 30 sp tabular, one step above [readout]. */
    public val readoutLarge: TextStyle,
    /** Numbers inside the twin-pod gauge cluster (pedal and steering readouts) — 24 sp tabular. */
    public val podsReadout: TextStyle,
    /** Uppercase captions and units (`ACC`, `BRK`, `STEER`, `RPM`, `km/h`, elapsed time; `DESIGN.md` `label`). */
    public val label: TextStyle,
    /** `GRR DRIVE LOG` wordmark (`DESIGN.md` `caption` / brand stamp). */
    public val brand: TextStyle,
    /** Friction-circle ring labels and the `PEAK 0.84 g` line — 13 sp tabular. */
    public val micro: TextStyle,
    /** Map attribution (`© OpenStreetMap`) — 10 sp, the smallest legible video type. */
    public val caption: TextStyle,
)

/** Spacing scale mirroring `WeftSpacing` and `DESIGN.md`'s 4 dp layout grid. */
@Immutable
public data class OverlayHudSpacing(
    public val xxs: Dp,
    public val xs: Dp,
    public val sm: Dp,
    public val md: Dp,
    public val lg: Dp,
    public val xl: Dp,
    public val xxl: Dp,
)

/** Corner shapes mirroring `WeftShapes` and `DESIGN.md`'s `rounded` tokens. */
@Immutable
public data class OverlayHudShapes(
    public val small: Shape,
    public val medium: Shape,
    public val large: Shape,
    public val pill: Shape,
)

/**
 * Combined token contract read by every HUD composable in `:feature:overlay`.
 *
 * This is a projection of the Weft / `DESIGN.md` roles, not an independent design system.
 * Android callers construct an instance from `LocalWeftTheme.current` with
 * `OverlayHudTheme.fromWeft(...)`; JVM Desktop callers use [OverlayHudDefaults.theme].
 */
@Immutable
public data class OverlayHudTheme(
    public val colors: OverlayHudColors,
    public val typography: OverlayHudTypography,
    public val spacing: OverlayHudSpacing,
    public val shapes: OverlayHudShapes,
) {
    /** Extended in `androidMain` with `fromWeft(theme: WeftTheme)`. */
    public companion object
}

/**
 * Single source of every literal colour, `Dp`, and text size in `:feature:overlay`.
 *
 * Component code reads only [LocalOverlayHudTheme] tokens and the default dimension constants below;
 * no component file contains literal colours, `dp`, or `sp` values.
 */
public object OverlayHudDefaults {
    /** Default video-HUD theme derived from `DESIGN.md`'s dark-cabin semantic roles. */
    public val theme: OverlayHudTheme = OverlayHudTheme(
        colors = OverlayHudColors(
            // DESIGN.md `surface-variant`: translucent cockpit black over dashcam footage.
            surface = Color(0xA60B0C0E),
            // DESIGN.md `surface-variant` at 0.58 alpha: the twin-pod fill, lighter than the legacy cards so the road behind shows through.
            podSurface = Color(0x940B0C0E),
            // DESIGN.md `outline`: subtle 1 dp card border.
            surfaceStroke = Color(0x1AFFFFFF),
            // DESIGN.md `on-surface`: crisp off-white primary readout text.
            text = Color(0xFFF4F5F7),
            // DESIGN.md `on-surface-variant`: muted cool grey for labels and units.
            textDim = Color(0x9EF4F5F7),
            // DESIGN.md `primary` (video instrument cyan; matches the launcher gauge foreground).
            accent = Color(0xFF38BDF8),
            // DESIGN.md `primary`: low end of the accelerator bar gradient.
            acceleratorLow = Color(0xFF38BDF8),
            // DESIGN.md `success`: high end of the accelerator bar gradient and route start dot.
            acceleratorHigh = Color(0xFF22C55E),
            // DESIGN.md `error`: brake bar fill and tachometer redline zone.
            brake = Color(0xFFEF4444),
            // DESIGN.md `on-surface-variant` (dimmed): untravelled route path on the inset card.
            routeDim = Color(0x42F4F5F7),
            // The chase camera's remaining road: the launcher's gauge cyan, bright enough to lead
            // the eye on dark-v11 without outshining the readouts.
            routeAhead = Color(0xFF22E1FF),
            // DESIGN.md `outline` (subtle): 3x3 reference grid on the mini route map.
            grid = Color(0x14FFFFFF),
            // DESIGN.md `outline`: gauge rim, tachometer track and pedal bar tracks.
            tube = Color(0x24FFFFFF),
        ),
        typography = OverlayHudTypography(
            // DESIGN.md `display` + `body-numeric` (`tnum`): hero speed number; monospace on video.
            hero = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 112.sp,
                letterSpacing = (-0.02).em,
                fontFeatureSettings = "tnum",
            ),
            // DESIGN.md `title` + `body-numeric` (`tnum`): RPM, steering angle and pedal readouts.
            readout = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 28.sp,
                fontFeatureSettings = "tnum",
            ),
            // The load-transfer pair in the right pod: larger than `readout`, still tabular.
            readoutLarge = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 30.sp,
                fontFeatureSettings = "tnum",
            ),
            // Pedal and steering numbers inside the 292 dp pod cluster.
            podsReadout = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 24.sp,
                fontFeatureSettings = "tnum",
            ),
            // DESIGN.md `label` + `tnum`: uppercase ACC / BRK / STEER / RPM / km/h captions.
            label = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                letterSpacing = 0.12.em,
                fontFeatureSettings = "tnum",
            ),
            // DESIGN.md `caption` / wordmark: GRR DRIVE LOG stamp.
            brand = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 0.28.em,
                fontFeatureSettings = "tnum",
            ),
            // Friction-circle reference labels and the PEAK readout.
            micro = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                fontFeatureSettings = "tnum",
            ),
            // Map attribution: the licence requires it to stay legible, so 10 sp is the floor.
            caption = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 10.sp,
                fontFeatureSettings = "tnum",
            ),
        ),
        // DESIGN.md `spacing`: 2/4/8/12/16/24/32 dp grid.
        spacing = OverlayHudSpacing(
            xxs = 2.dp,
            xs = 4.dp,
            sm = 8.dp,
            md = 12.dp,
            lg = 16.dp,
            xl = 24.dp,
            xxl = 32.dp,
        ),
        // DESIGN.md `rounded`: 4/10/22/999 dp corners tuned for 1080p video legibility.
        shapes = OverlayHudShapes(
            small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(10.dp),
            large = RoundedCornerShape(22.dp),
            pill = RoundedCornerShape(999.dp),
        ),
    )

    /** Default diameter of [SteeringWheelGauge]. */
    public val SteeringWheelSize: Dp = 200.dp

    /** Default track height of [PedalBarsGauge]. */
    public val PedalBarsHeight: Dp = 200.dp

    /** Default width of each pedal bar track in [PedalBarsGauge]. */
    public val PedalBarWidth: Dp = 26.dp

    /** Default diameter of [RpmSpeedArcGauge]. */
    public val RpmSpeedArcSize: Dp = 320.dp

    /** Default side length of [MiniRouteMap]. */
    public val MiniRouteMapSize: Dp = 320.dp

    /** Default side length of the [GForceGauge] friction circle (204 dp ≈ 2.1× the old square plot). */
    public val GForceGaugeSize: Dp = 204.dp

    /** Square g-plot side used when the G gauge sits inside the legacy corner/strip cluster. */
    public val GForceCompactSize: Dp = 96.dp

    /** Thickness of the stand-alone lateral/longitudinal G bars. */
    public val GForceAxisBarThickness: Dp = 8.dp

    /** Length of the horizontal lateral-g bar drawn under the stand-alone friction circle. */
    public val GForceAxisBarLength: Dp = 160.dp

    /** Length of the vertical longitudinal-g bar drawn left of the stand-alone friction circle. */
    public val GForceLongitudinalBarLength: Dp = 136.dp

    /** Smallest dial that still shows the `0.5` / `1.0` ring labels without them colliding. */
    public val GForceRingLabelMinSize: Dp = 140.dp

    /** Speed/RPM arc diameter inside the twin-pod cluster (the legacy corner arc is 320 dp). */
    public val PodsArcSize: Dp = 292.dp

    /** Steering wheel diameter inside the twin-pod cluster. */
    public val PodsSteeringSize: Dp = 116.dp

    /** Pedal bar track height inside the twin-pod cluster (keeps the 200 dp stand-alone default). */
    public val PodsPedalHeight: Dp = 176.dp

    /** Width of the route card inside the right pod. */
    public val RouteCardWidth: Dp = 200.dp

    /** Height of the route card inside the right pod (slightly taller than wide, matching the pod). */
    public val RouteCardHeight: Dp = 204.dp

    /** Width of the 1920×1080 reference frame absolute HUD coordinates are authored in. */
    public val ReferenceFrameWidth: Dp = 1920.dp

    /** Height of the 1920×1080 reference frame absolute HUD coordinates are authored in. */
    public val ReferenceFrameHeight: Dp = 1080.dp

    /** Outer safe-margin padding around the full-frame [DriveHudOverlay] root. */
    public val FramePadding: Dp = 48.dp

    /** Inner card padding and spacing between adjacent gauges inside [DriveHudOverlay]. */
    public val ClusterGap: Dp = 32.dp

    /** Default hairline border width on HUD cards (`1.dp`). */
    public val SurfaceStrokeWidth: Dp = 1.dp

    /** Reference viewport width used by the in-app HUD simulator before scaling to screen width. */
    public val SimulatorFrameWidth: Dp = 1080.dp

    /** Reference viewport height used by the in-app HUD simulator before scaling to screen width. */
    public val SimulatorFrameHeight: Dp = 608.dp

    /** Dark preview backdrop so translucent HUD cards remain legible in IDE previews. */
    internal val PreviewBackdrop: Color = Color(0xFF121317)

    /** Preview viewport width for full-frame overlay layouts. */
    internal val PreviewOverlayWidth: Dp = 1920.dp

    /** Preview viewport height for [OverlayHudLayout.Corner]. */
    internal val PreviewOverlayHeight: Dp = 1080.dp

    /** Preview viewport height for [OverlayHudLayout.BottomStrip]. */
    internal val PreviewBottomStripHeight: Dp = 540.dp
}

/** CompositionLocal carrying the active [OverlayHudTheme] to every HUD component. */
public val LocalOverlayHudTheme: ProvidableCompositionLocal<OverlayHudTheme> =
    staticCompositionLocalOf { OverlayHudDefaults.theme }

/**
 * Provides [theme] to [content] through [LocalOverlayHudTheme].
 *
 * Desktop renderers call this with the default [OverlayHudDefaults.theme]; Android screens pass
 * `OverlayHudTheme.fromWeft(LocalWeftTheme.current)` so the HUD inherits the installed design
 * system's tokens.
 */
@Composable
public fun ProvideOverlayHudTheme(
    theme: OverlayHudTheme = OverlayHudDefaults.theme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalOverlayHudTheme provides theme, content = content)
}
