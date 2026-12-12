package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.GForcePoint
import com.easternkite.grrdrivelog.core.InterpolatedTelemetryFrame

/** Spatial arrangement of the telemetry gauges inside [DriveHudOverlay]. */
public enum class OverlayHudLayout {
    /** Brand top-left, telemetry cluster bottom-left, mini route map bottom-right. */
    Corner,

    /** Single translucent strip anchored along the bottom edge holding all gauges in a row. */
    BottomStrip,

    /**
     * Twin pods (research option A): the instrument cluster in a bottom-left pod, the friction
     * circle, load numbers and map in a bottom-right pod, and the steering wheel area left empty.
     * Authored in the 1920×1080 reference frame, see [HudPodsGeometry] and [HudReferenceFrame].
     */
    Pods,
}

/**
 * Full-frame transparent drive telemetry HUD composing [RpmSpeedArcGauge], [PedalBarsGauge],
 * [SteeringWheelGauge], [GForceGauge] and [MiniRouteMap].
 *
 * The root container is intentionally transparent — it never paints the full frame — so rendered
 * PNG/WebM/ProRes frames composite cleanly over dashcam footage and Android previews can layer it
 * over camera or map surfaces.
 *
 * [gForceTrail] and [peakGForce] feed the friction circle's fading trail and session peak;
 * [mapBackdrop] is a prepared whole-route image drawn under the track, [mapTiles] a per-frame
 * follow-camera tile source (the video HUD's default: the tile under the car is cropped to the card
 * and only the road ahead is drawn), [mapViewMeters] the ground width that card shows, and
 * [mapCredit] is the attribution line the map provider's licence requires.
 *
 * [showBrand] draws the `GRR DRIVE LOG` wordmark and its elapsed/distance line in the legacy
 * [OverlayHudLayout.Corner] and [OverlayHudLayout.BottomStrip] layouts only. The
 * [OverlayHudLayout.Pods] layout never draws it, so the windshield above the pods stays clear. The
 * pods draw no footer line either, and the left pod ends tight under the arc so the cards cover as
 * little of the road as possible.
 */
@Composable
public fun DriveHudOverlay(
    frame: InterpolatedTelemetryFrame,
    route: List<DriveSample>,
    modifier: Modifier = Modifier,
    layout: OverlayHudLayout = OverlayHudLayout.Corner,
    showBrand: Boolean = true,
    gForceTrail: List<GForcePoint> = emptyList(),
    peakGForce: GForcePoint? = null,
    mapBackdrop: ImageBitmap? = null,
    mapCredit: String? = null,
    mapTiles: MapTileSource? = null,
    mapViewMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) {
    when (layout) {
        OverlayHudLayout.Pods -> PodsHudOverlay(
            frame = frame,
            route = route,
            modifier = modifier,
            gForceTrail = gForceTrail,
            peakGForce = peakGForce,
            mapBackdrop = mapBackdrop,
            mapCredit = mapCredit,
            mapTiles = mapTiles,
            mapViewMeters = mapViewMeters,
        )

        OverlayHudLayout.Corner, OverlayHudLayout.BottomStrip -> ClusteredHudOverlay(
            frame = frame,
            route = route,
            modifier = modifier,
            layout = layout,
            showBrand = showBrand,
            gForceTrail = gForceTrail,
            peakGForce = peakGForce,
            mapBackdrop = mapBackdrop,
            mapCredit = mapCredit,
            mapTiles = mapTiles,
            mapViewMeters = mapViewMeters,
        )
    }
}

// WEFT_MISSING_COMPOSE_PREVIEW: Corner/BottomStrip layout internals; covered by DriveHudOverlayCornerPreview and DriveHudOverlayBottomStripPreview.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun ClusteredHudOverlay(
    frame: InterpolatedTelemetryFrame,
    route: List<DriveSample>,
    modifier: Modifier,
    layout: OverlayHudLayout,
    showBrand: Boolean,
    gForceTrail: List<GForcePoint>,
    peakGForce: GForcePoint?,
    mapBackdrop: ImageBitmap?,
    mapCredit: String?,
    mapTiles: MapTileSource?,
    mapViewMeters: Double,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val shapes = theme.shapes

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(OverlayHudDefaults.FramePadding),
    ) {
        if (layout == OverlayHudLayout.Corner) {
            if (showBrand) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clip(shapes.medium)
                        .background(colors.surface)
                        .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.medium)
                        .padding(horizontal = spacing.md, vertical = spacing.sm),
                ) {
                    BrandWordmark(showSessionLine = true, frame = frame)
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .clip(shapes.large)
                    .background(colors.surface)
                    .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.large)
                    .padding(OverlayHudDefaults.ClusterGap),
                horizontalArrangement = Arrangement.spacedBy(OverlayHudDefaults.ClusterGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClusterGauges(frame = frame, gForceTrail = gForceTrail, peakGForce = peakGForce)
            }

            MiniRouteMap(
                samples = route,
                progress = frame.progress,
                background = mapBackdrop,
                headingDegrees = frame.headingDegrees?.toFloat(),
                credit = mapCredit,
                fix = frame.routeFix(),
                mapTiles = mapTiles,
                viewWidthMeters = mapViewMeters,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        } else {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .clip(shapes.large)
                    .background(colors.surface)
                    .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.large)
                    .padding(OverlayHudDefaults.ClusterGap),
                horizontalArrangement = Arrangement.spacedBy(OverlayHudDefaults.ClusterGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showBrand) {
                    BrandWordmark(showSessionLine = true, frame = frame)
                }
                ClusterGauges(frame = frame, gForceTrail = gForceTrail, peakGForce = peakGForce)
                MiniRouteMap(
                    samples = route,
                    progress = frame.progress,
                    background = mapBackdrop,
                    headingDegrees = frame.headingDegrees?.toFloat(),
                    credit = mapCredit,
                    fix = frame.routeFix(),
                    mapTiles = mapTiles,
                    viewWidthMeters = mapViewMeters,
                )
            }
        }
    }
}

/** The four gauges of the legacy cluster, with the G readouts stacked above and below its plot. */
// WEFT_MISSING_COMPOSE_PREVIEW: Gauge row inside the cluster; covered by DriveHudOverlayCornerPreview.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun ClusterGauges(
    frame: InterpolatedTelemetryFrame,
    gForceTrail: List<GForcePoint>,
    peakGForce: GForcePoint?,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing

    RpmSpeedArcGauge(
        speedKph = frame.speedKph,
        rpm = frame.rpm,
        gear = frame.gear,
        gearSelector = frame.gearSelector,
    )
    PedalBarsGauge(
        accelPercent = frame.accelPedalPercent,
        brakePercent = frame.brakePercent,
        throttleFallbackPercent = frame.throttlePercent,
    )
    SteeringWheelGauge(
        steeringAngleDeg = frame.steeringAngleDeg,
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(
            text = formatG(frame.longitudinalG),
            style = typography.readout.copy(color = colors.text),
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(spacing.xs))
        GForceGauge(
            lateralG = frame.lateralG,
            longitudinalG = frame.longitudinalG,
            trail = gForceTrail,
            peak = peakGForce,
            size = OverlayHudDefaults.GForceCompactSize,
        )
        Spacer(modifier = Modifier.height(spacing.xs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                text = formatG(frame.lateralG),
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(spacing.xxs))
            BasicText(
                text = "G",
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }
    }
}

/**
 * `GRR DRIVE LOG` wordmark with the optional elapsed/distance line underneath, for the legacy
 * [OverlayHudLayout.Corner] and [OverlayHudLayout.BottomStrip] layouts.
 */
// WEFT_MISSING_COMPOSE_PREVIEW: Brand line fragment without a frame of its own; covered by the three DriveHudOverlay previews.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun BrandWordmark(showSessionLine: Boolean, frame: InterpolatedTelemetryFrame) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                text = "GRR",
                style = typography.brand.copy(color = colors.accent),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(spacing.xs))
            BasicText(
                text = "DRIVE LOG",
                style = typography.brand.copy(color = colors.text),
                maxLines = 1,
            )
        }
        if (showSessionLine) {
            Spacer(modifier = Modifier.height(spacing.xxs))
            BasicText(
                text = formatElapsed(frame.elapsedMs) + " \u2022 " + formatDistanceKm(frame.distanceMeters),
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }
    }
}

/**
 * Twin-pod layout: instrument pod bottom-left and G/map pod bottom-right, with the steering wheel,
 * instrument cluster and windshield area above the pods left untouched.
 */
// WEFT_MISSING_COMPOSE_PREVIEW: Twin-pod layout internals; covered by DriveHudOverlayPodsPreview.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun PodsHudOverlay(
    frame: InterpolatedTelemetryFrame,
    route: List<DriveSample>,
    modifier: Modifier,
    gForceTrail: List<GForcePoint>,
    peakGForce: GForcePoint?,
    mapBackdrop: ImageBitmap?,
    mapCredit: String?,
    mapTiles: MapTileSource?,
    mapViewMeters: Double,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val shapes = theme.shapes
    val cardModifier = Modifier
        .clip(shapes.large)
        .background(colors.podSurface)
        .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.large)

    HudReferenceFrame(modifier = modifier.fillMaxSize()) {
        // Left pod: speed/RPM arc, pedal bars and steering wheel — no footer line, the pod ends tight under the arc.
        Box(
            modifier = Modifier
                .offset(x = HudPodsGeometry.LeftPod.left, y = HudPodsGeometry.LeftPod.top)
                .size(HudPodsGeometry.LeftPod.width, HudPodsGeometry.LeftPod.height)
                .then(cardModifier),
        ) {
            RpmSpeedArcGauge(
                speedKph = frame.speedKph,
                rpm = frame.rpm,
                gear = frame.gear,
                gearSelector = frame.gearSelector,
                size = OverlayHudDefaults.PodsArcSize,
                modifier = Modifier.offset(
                    x = HudPodsGeometry.SpeedArc.left - HudPodsGeometry.LeftPod.left,
                    y = HudPodsGeometry.SpeedArc.top - HudPodsGeometry.LeftPod.top,
                ),
            )
            PedalBarsGauge(
                accelPercent = frame.accelPedalPercent,
                brakePercent = frame.brakePercent,
                throttleFallbackPercent = frame.throttlePercent,
                height = OverlayHudDefaults.PodsPedalHeight,
                readoutStyle = typography.podsReadout,
                modifier = Modifier.offset(
                    x = HudPodsGeometry.PedalBars.left - HudPodsGeometry.LeftPod.left,
                    y = HudPodsGeometry.PedalBars.top - HudPodsGeometry.LeftPod.top,
                ),
            )
            SteeringWheelGauge(
                steeringAngleDeg = frame.steeringAngleDeg,
                size = OverlayHudDefaults.PodsSteeringSize,
                readoutStyle = typography.podsReadout,
                modifier = Modifier.offset(
                    x = HudPodsGeometry.SteeringWheel.left - HudPodsGeometry.LeftPod.left,
                    y = HudPodsGeometry.SteeringWheel.top - HudPodsGeometry.LeftPod.top,
                ),
            )
        }

        // Right pod: friction circle, load numbers, route card.
        Box(
            modifier = Modifier
                .offset(x = HudPodsGeometry.RightPod.left, y = HudPodsGeometry.RightPod.top)
                .size(HudPodsGeometry.RightPod.width, HudPodsGeometry.RightPod.height)
                .then(cardModifier),
        ) {
            GForceGauge(
                lateralG = frame.lateralG,
                longitudinalG = frame.longitudinalG,
                trail = gForceTrail,
                peak = peakGForce,
                size = OverlayHudDefaults.GForceGaugeSize,
                modifier = Modifier.offset(
                    x = HudPodsGeometry.GForceCircle.left - HudPodsGeometry.RightPod.left,
                    y = HudPodsGeometry.GForceCircle.top - HudPodsGeometry.RightPod.top,
                ),
            )
            Column(
                modifier = Modifier
                    .offset(
                        x = HudPodsGeometry.GForceReadouts.left - HudPodsGeometry.RightPod.left,
                        y = HudPodsGeometry.GForceReadouts.top - HudPodsGeometry.RightPod.top,
                    )
                    .width(HudPodsGeometry.GForceReadouts.width)
                    .height(HudPodsGeometry.GForceReadouts.height),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.Start,
            ) {
                BasicText(
                    text = formatG(frame.lateralG),
                    style = typography.readoutLarge.copy(color = colors.text),
                    maxLines = 1,
                )
                BasicText(
                    text = formatG(frame.longitudinalG),
                    style = typography.readoutLarge.copy(color = colors.textDim),
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.height(spacing.sm))
                BasicText(
                    text = "PEAK " + formatPeakG(peakGForce?.magnitude) + " g",
                    style = typography.micro.copy(color = colors.textDim.copy(alpha = 0.8f)),
                    maxLines = 1,
                )
            }
            MiniRouteMap(
                samples = route,
                progress = frame.progress,
                headingDegrees = frame.headingDegrees?.toFloat(),
                size = OverlayHudDefaults.RouteCardWidth,
                height = OverlayHudDefaults.RouteCardHeight,
                background = mapBackdrop,
                credit = mapCredit,
                fix = frame.routeFix(),
                mapTiles = mapTiles,
                viewWidthMeters = mapViewMeters,
                modifier = Modifier.offset(
                    x = HudPodsGeometry.RouteCard.left - HudPodsGeometry.RightPod.left,
                    y = HudPodsGeometry.RouteCard.top - HudPodsGeometry.RightPod.top,
                ),
            )
        }
    }
}

/** The frame's position in the route card's follow-camera frame, or `null` for an empty log. */
private fun InterpolatedTelemetryFrame.routeFix(): RouteFix? =
    if (index >= 0 && lat.isFinite() && lon.isFinite()) RouteFix(lat = lat, lon = lon, index = index) else null

private val samplePreviewFrame: InterpolatedTelemetryFrame = InterpolatedTelemetryFrame(
    tMs = 15_000L,
    elapsedMs = 153_000L,
    lat = 37.5205,
    lon = 126.9220,
    speedKph = 92.4,
    headingDegrees = 42.0,
    rpm = 2450.0,
    throttlePercent = 35.0,
    steeringAngleDeg = -18.0,
    brakePercent = 0.0,
    accelPedalPercent = 42.0,
    gear = 3,
    gearSelector = "D3",
    lateralG = 0.42,
    longitudinalG = -0.18,
    coolantTempC = 86.0,
    distanceMeters = 1_240.0,
    progress = 0.65f,
    index = 3,
    held = false,
)

private val samplePreviewTrail: List<GForcePoint> = List(30) { index ->
    val progress = index / 29.0
    GForcePoint(
        lateral = 0.05 + 0.55 * progress,
        longitudinal = -0.05 - 0.25 * progress,
    )
}

@Preview
@Composable
private fun DriveHudOverlayCornerPreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .size(OverlayHudDefaults.PreviewOverlayWidth, OverlayHudDefaults.PreviewOverlayHeight)
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            DriveHudOverlay(
                frame = samplePreviewFrame,
                route = samplePreviewRoute,
                layout = OverlayHudLayout.Corner,
                gForceTrail = samplePreviewTrail,
                peakGForce = GForcePoint(0.62, 0.55),
            )
        }
    }
}

@Preview
@Composable
private fun DriveHudOverlayBottomStripPreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .size(OverlayHudDefaults.PreviewOverlayWidth, OverlayHudDefaults.PreviewBottomStripHeight)
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            DriveHudOverlay(
                frame = samplePreviewFrame,
                route = samplePreviewRoute,
                layout = OverlayHudLayout.BottomStrip,
            )
        }
    }
}

@Preview
@Composable
private fun DriveHudOverlayPodsPreview() {
    ProvideOverlayHudTheme {
        Box(
            modifier = Modifier
                .size(OverlayHudDefaults.PreviewOverlayWidth, OverlayHudDefaults.PreviewOverlayHeight)
                .background(OverlayHudDefaults.PreviewBackdrop),
        ) {
            DriveHudOverlay(
                frame = samplePreviewFrame,
                route = samplePreviewRoute,
                layout = OverlayHudLayout.Pods,
                gForceTrail = samplePreviewTrail,
                peakGForce = GForcePoint(0.62, 0.55),
            )
        }
    }
}
