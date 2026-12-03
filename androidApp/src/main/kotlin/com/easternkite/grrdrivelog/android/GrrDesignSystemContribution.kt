package com.easternkite.grrdrivelog.android

import run.thespot.weft.core.WeftConfig
import run.thespot.weft.core.WeftContribution
import run.thespot.weft.designsystem.montage.MontageDesignSystem

/**
 * The app's one design system: Montage, always in its dark cabin theme.
 *
 * It is a named type instead of an inline `WeftContribution { }` lambda because Koin keeps a single
 * definition per primary type; see [GrrAppModule.weft] for the failure that motivated it.
 */
public class GrrDesignSystemContribution : WeftContribution {
    override fun install(config: WeftConfig): Unit {
        config.install(MontageDesignSystem) {
            darkTheme = true
        }
    }
}
