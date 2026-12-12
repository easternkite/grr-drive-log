package com.easternkite.grrdrivelog.core

/**
 * Which range the transmission selector stands in.
 *
 * The OBD-II `01A4` answer this app used to read only knows "neutral or park" and a forward gear
 * number; the transmission controller's DID `01A0` tells park, reverse and neutral apart and says
 * whether the driver moved the lever into the manual gate, so the HUD can print `P`, `R`, `N`,
 * `D3` or `M2` the way the cluster does.
 */
public enum class GearRange {
    PARK,
    REVERSE,
    NEUTRAL,

    /** Automatic gate with the current gear: `D1`–`D8`. */
    DRIVE,

    /** Manual gate with the current gear: `M1`–`M8`. */
    MANUAL,
}

/**
 * Selector position and current gear of one `7E1 2201A0` answer.
 *
 * [gear] is the gear the transmission is actually in (`1`–[MAX_SELECTOR_GEAR]) and stays `null` for
 * park, reverse and neutral, where the block reports the selector byte only. [label] is the text the
 * HUD chip and the log's `gsel` key carry: `P`, `R`, `N`, `D1`–`D8`, `M1`–`M8`.
 */
public data class GearSelector(
    public val range: GearRange,
    public val gear: Int? = null,
) {
    /** True when the lever sits in the manual gate; the DID reports it as a bit, not as a byte. */
    public val manual: Boolean
        get() = range == GearRange.MANUAL

    /** `P`, `R`, `N`, `D3`, `M2`: what the cluster and the log show. */
    public val label: String
        get() = when (range) {
            GearRange.PARK -> "P"
            GearRange.REVERSE -> "R"
            GearRange.NEUTRAL -> "N"
            GearRange.DRIVE -> "D${gear ?: 1}"
            GearRange.MANUAL -> "M${gear ?: 1}"
        }

    public companion object {
        /**
         * Reads [label] back into a selector, or `null` when it is not one the car can report.
         *
         * The log codec uses this to reject a `gsel` value a hand-edited file or a newer writer could
         * carry, and the HUD formatters use it to decide whether a label is safe to print.
         */
        public fun fromLabel(label: String?): GearSelector? = when (label) {
            null -> null
            "P" -> GearSelector(GearRange.PARK)
            "R" -> GearSelector(GearRange.REVERSE)
            "N" -> GearSelector(GearRange.NEUTRAL)
            else -> {
                val range = when (label.firstOrNull()) {
                    'D' -> GearRange.DRIVE
                    'M' -> GearRange.MANUAL
                    else -> null
                }
                val gear = label.drop(1).toIntOrNull()
                if (range == null || gear == null || gear !in 1..MAX_SELECTOR_GEAR) {
                    null
                } else {
                    GearSelector(range, gear)
                }
            }
        }
    }
}

/**
 * Highest forward gear the transmission block reports (`D8`/`M8`).
 *
 * This is the selector block's own ceiling and is kept apart from [MAX_GEAR], which is the wider
 * range the standard `01A4` PID allows.
 */
public const val MAX_SELECTOR_GEAR: Int = 8
