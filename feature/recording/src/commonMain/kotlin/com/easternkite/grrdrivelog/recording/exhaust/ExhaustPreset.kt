package com.easternkite.grrdrivelog.recording.exhaust

/**
 * Engine preset whose pre-rendered loop bank drives the virtual exhaust synthesizer.
 *
 * Each preset maps to a directory of loop bands under `androidApp/src/main/assets/<assetDir>`.
 */
public enum class ExhaustPreset(
    public val id: String,
    public val label: String,
    public val assetDir: String,
) {
    BMW_M52B28("bmw-m52b28", "BMW M52B28 직렬 6기통", "exhaust/bmw-m52b28"),
    V8_MUSCLE_620("v8-muscle-620", "6.2L 머슬 V8", "exhaust/v8-muscle-620"),
    HONDA_B18C5("honda-b18c5", "혼다 B18C5 VTEC", "exhaust/honda-b18c5"),
    SUBARU_EJ25("subaru-ej25", "스바루 EJ25 박서", "exhaust/subaru-ej25"),
    ;

    public companion object {
        /** Preset selected before the user picks one or when a stored id is unknown. */
        public val DEFAULT: ExhaustPreset = BMW_M52B28

        /** Resolves a persisted preset [id], falling back to [DEFAULT] on null or unknown values. */
        public fun fromId(id: String?): ExhaustPreset {
            if (id.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.id == id } ?: DEFAULT
        }
    }
}
