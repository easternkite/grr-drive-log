package com.easternkite.grrdrivelog.overlay

import run.thespot.weft.core.designsystem.WeftTheme

/**
 * Projects the installed Weft design system's tokens onto the [OverlayHudTheme] contract.
 *
 * The overlay token contract is a projection of the Weft / `DESIGN.md` semantic roles, not a
 * second design system: Android callers pass `OverlayHudTheme.fromWeft(LocalWeftTheme.current)` to
 * [ProvideOverlayHudTheme] so the identical HUD composables render with the app's active design
 * system palette, typography family, spacing grid and corner shapes.
 */
public fun OverlayHudTheme.Companion.fromWeft(theme: WeftTheme): OverlayHudTheme = OverlayHudTheme(
    colors = OverlayHudColors(
        surface = theme.colors.surfaceVariant.copy(alpha = 0.78f),
        podSurface = theme.colors.surfaceVariant.copy(alpha = 0.58f),
        surfaceStroke = theme.colors.outline,
        text = theme.colors.onSurface,
        textDim = theme.colors.onSurfaceVariant,
        accent = theme.colors.primary,
        acceleratorLow = theme.colors.primary,
        acceleratorHigh = theme.colors.success,
        brake = theme.colors.error,
        routeDim = theme.colors.onSurfaceVariant,
        routeAhead = theme.colors.primary,
        grid = theme.colors.outline,
        tube = theme.colors.outline,
    ),
    typography = OverlayHudTypography(
        hero = theme.typography.display.copy(fontFeatureSettings = "tnum"),
        readout = theme.typography.title.copy(fontFeatureSettings = "tnum"),
        readoutLarge = theme.typography.headline.copy(fontFeatureSettings = "tnum"),
        podsReadout = theme.typography.title.copy(fontFeatureSettings = "tnum"),
        label = theme.typography.label.copy(fontFeatureSettings = "tnum"),
        brand = theme.typography.caption,
        micro = theme.typography.label.copy(fontFeatureSettings = "tnum"),
        caption = theme.typography.caption,
    ),
    spacing = OverlayHudSpacing(
        xxs = theme.spacing.xxs,
        xs = theme.spacing.xs,
        sm = theme.spacing.sm,
        md = theme.spacing.md,
        lg = theme.spacing.lg,
        xl = theme.spacing.xl,
        xxl = theme.spacing.xxl,
    ),
    shapes = OverlayHudShapes(
        small = theme.shapes.small,
        medium = theme.shapes.medium,
        large = theme.shapes.large,
        pill = theme.shapes.pill,
    ),
)
