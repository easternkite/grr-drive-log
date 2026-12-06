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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.tooling.preview.Preview
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.InterpolatedTelemetryFrame

/** Spatial arrangement of the four telemetry gauges inside [DriveHudOverlay]. */
public enum class OverlayHudLayout {
    /** Brand top-left, telemetry cluster bottom-left, mini route map bottom-right. */
    Corner,

    /** Single translucent strip anchored along the bottom edge holding all gauges in a row. */
    BottomStrip,
}

/**
 * Full-frame transparent drive telemetry HUD composing [RpmSpeedArcGauge], [PedalBarsGauge],
 * [SteeringWheelGauge], and [MiniRouteMap].
 *
 * The root container is intentionally transparent — it never paints the full frame — so rendered
 * PNG/WebM/ProRes frames composite cleanly over dashcam footage and Android previews can layer it
 * over camera or map surfaces.
 */
@Composable
public fun DriveHudOverlay(
    frame: InterpolatedTelemetryFrame,
    route: List<DriveSample>,
    modifier: Modifier = Modifier,
    layout: OverlayHudLayout = OverlayHudLayout.Corner,
    showBrand: Boolean = true,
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
        when (layout) {
            OverlayHudLayout.Corner -> {
                if (showBrand) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .clip(shapes.medium)
                            .background(colors.surface)
                            .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.medium)
                            .padding(horizontal = spacing.md, vertical = spacing.sm),
                    ) {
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
                        Spacer(modifier = Modifier.height(spacing.xxs))
                        BasicText(
                            text = formatElapsed(frame.elapsedMs),
                            style = typography.label.copy(color = colors.textDim),
                            maxLines = 1,
                        )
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
                    RpmSpeedArcGauge(
                        speedKph = frame.speedKph,
                        rpm = frame.rpm,
                    )
                    PedalBarsGauge(
                        accelPercent = frame.accelPedalPercent,
                        brakePercent = frame.brakePercent,
                        throttleFallbackPercent = frame.throttlePercent,
                    )
                    SteeringWheelGauge(
                        steeringAngleDeg = frame.steeringAngleDeg,
                    )
                    GForceGauge(
                        lateralG = frame.lateralG,
                        longitudinalG = frame.longitudinalG,
                    )
                }

                MiniRouteMap(
                    samples = route,
                    progress = frame.progress,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }

            OverlayHudLayout.BottomStrip -> {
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
                            Spacer(modifier = Modifier.height(spacing.xs))
                            BasicText(
                                text = formatElapsed(frame.elapsedMs),
                                style = typography.label.copy(color = colors.textDim),
                                maxLines = 1,
                            )
                        }
                    }

                    RpmSpeedArcGauge(
                        speedKph = frame.speedKph,
                        rpm = frame.rpm,
                    )
                    PedalBarsGauge(
                        accelPercent = frame.accelPedalPercent,
                        brakePercent = frame.brakePercent,
                        throttleFallbackPercent = frame.throttlePercent,
                    )
                    SteeringWheelGauge(
                        steeringAngleDeg = frame.steeringAngleDeg,
                    )
                    GForceGauge(
                        lateralG = frame.lateralG,
                        longitudinalG = frame.longitudinalG,
                    )
                    MiniRouteMap(
                        samples = route,
                        progress = frame.progress,
                    )
                }
            }
        }
    }
}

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
    lateralG = 0.42,
    longitudinalG = -0.18,
    coolantTempC = 86.0,
    distanceMeters = 1_240.0,
    progress = 0.65f,
    index = 3,
    held = false,
)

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
