package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview

/**
 * Transmission gear chip for the speed arc: the selector label the car reported (`P`, `R`, `N`, `D3`,
 * `M2`) when the log has one, otherwise the `01A4` byte as `N` or `1`–`10`, drawn in `accent` on the
 * card `surface` so it reads over bright and dark footage alike.
 *
 * The chip is only composed when a reading exists (`selector` or `gear` is not null), so a log
 * recorded without an OBD-II adapter renders exactly as before. [formatGearSelector] supplies the
 * text, so a value that slipped past validation still shows an en dash instead of a wrong gear.
 */
@Composable
public fun GearBadge(
    gear: Int?,
    modifier: Modifier = Modifier,
    readoutStyle: TextStyle? = null,
    selector: String? = null,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val shapes = theme.shapes
    val style = readoutStyle ?: typography.readout

    Box(
        modifier = modifier
            .clip(shapes.pill)
            .background(colors.surface)
            .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, shapes.pill)
            .padding(horizontal = spacing.md, vertical = spacing.xxs),
    ) {
        BasicText(
            text = formatGearSelector(selector, gear),
            style = style.copy(color = colors.accent),
            maxLines = 1,
        )
    }
}

@Preview
@Composable
private fun GearBadgePreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                GearBadge(gear = 0)
                GearBadge(gear = 3)
                GearBadge(gear = 10)
                GearBadge(gear = null, selector = "P")
                GearBadge(gear = null, selector = "D3")
                GearBadge(gear = null, selector = "M2")
                GearBadge(gear = null, readoutStyle = LocalOverlayHudTheme.current.typography.podsReadout)
            }
        }
    }
}
