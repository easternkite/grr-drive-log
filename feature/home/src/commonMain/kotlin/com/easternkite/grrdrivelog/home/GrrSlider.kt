package com.easternkite.grrdrivelog.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import run.thespot.weft.core.WeftApp
import run.thespot.weft.core.designsystem.LocalWeftTheme
import run.thespot.weft.core.designsystem.WeftSurface
import run.thespot.weft.core.designsystem.WeftText
import run.thespot.weft.core.designsystem.WeftTextRole
import kotlin.math.roundToInt

/**
 * Token-composed horizontal slider used where the installed Weft leaf does not provide a slider
 * primitive yet.
 *
 * Reads every colour, spacing step, typography role and corner shape exclusively from
 * [LocalWeftTheme]; must be replaced by a Weft slider once the leaf provides one.
 */
@Composable
public fun GrrSlider(
    label: String,
    value: String,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val theme = LocalWeftTheme.current
    val colors = theme.colors
    val spacing = theme.spacing
    val shapes = theme.shapes
    val clamped = fraction.coerceIn(0f, 1f)
    val latestOnFractionChange by rememberUpdatedState(onFractionChange)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeftText(
                text = label,
                modifier = Modifier.weight(1f),
                role = WeftTextRole.Label,
                color = if (enabled) colors.onSurface else colors.onDisabled,
                maxLines = 1,
            )
            Spacer(Modifier.width(spacing.sm))
            WeftText(
                text = value,
                role = WeftTextRole.Label,
                color = if (enabled) colors.primary else colors.onDisabled,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(spacing.xs))

        val thumbSize = spacing.md
        val trackHeight = spacing.xs + spacing.xxs
        val density = LocalDensity.current

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(spacing.xl),
            contentAlignment = Alignment.CenterStart,
        ) {
            val trackWidthPx = constraints.maxWidth.coerceAtLeast(1)
            val thumbPx = with(density) { thumbSize.roundToPx() }
            val travelPx = (trackWidthPx - thumbPx).coerceAtLeast(0)
            val thumbOffsetX = (travelPx * clamped).roundToInt()

            val latestTrackWidthPx by rememberUpdatedState(trackWidthPx)
            val latestThumbPx by rememberUpdatedState(thumbPx)

            fun fractionForX(x: Float): Float {
                val travel = (latestTrackWidthPx - latestThumbPx).coerceAtLeast(1).toFloat()
                return ((x - latestThumbPx / 2f) / travel).coerceIn(0f, 1f)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(spacing.xl)
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures { offset ->
                            latestOnFractionChange(fractionForX(offset.x))
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                latestOnFractionChange(fractionForX(offset.x))
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                latestOnFractionChange(fractionForX(change.position.x))
                            },
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .clip(shapes.pill)
                        .background(if (enabled) colors.outline else colors.disabledContainer),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(clamped)
                        .height(trackHeight)
                        .clip(shapes.pill)
                        .background(if (enabled) colors.primary else colors.onDisabled),
                )
                Box(
                    modifier = Modifier
                        .offset { IntOffset(thumbOffsetX, 0) }
                        .size(thumbSize)
                        .clip(shapes.pill)
                        .background(if (enabled) colors.onPrimary else colors.disabledContainer)
                        .border(
                            width = spacing.xxs,
                            color = if (enabled) colors.primary else colors.onDisabled,
                            shape = shapes.pill,
                        ),
                )
            }
        }
    }
}

@Preview(name = "GrrSlider · 활성", showBackground = true, widthDp = 380)
@Composable
private fun GrrSliderEnabledPreview() {
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(color = theme.colors.background) {
            GrrSlider(
                label = "엔진 RPM",
                value = "3200 RPM",
                fraction = 0.37f,
                onFractionChange = {},
                enabled = true,
                modifier = Modifier.padding(theme.spacing.lg),
            )
        }
    }
}

@Preview(name = "GrrSlider · 비활성", showBackground = true, widthDp = 380)
@Composable
private fun GrrSliderDisabledPreview() {
    WeftApp(previewWeft) {
        val theme = LocalWeftTheme.current
        WeftSurface(color = theme.colors.background) {
            GrrSlider(
                label = "속도",
                value = "84 km/h",
                fraction = 0.42f,
                onFractionChange = {},
                enabled = false,
                modifier = Modifier.padding(theme.spacing.lg),
            )
        }
    }
}
