package app.machi.scene

/**
 * Weather → scene thresholds. Defaults are the spec's; city.json (`thresholds`) may override any of them.
 */
data class SceneThresholds(
    /** At or below: snow on roofs (LIGHT) and frost on the trees. */
    val snowOnC: Double = 0.0,
    /** At or below (or while it snows): snow everywhere (HEAVY). */
    val snowHeavyC: Double = -5.0,
    /** Snow leaves only when it is at least this warm… */
    val snowOffC: Double = 2.0,
    /** …and it has been warm without snowfall for this long. */
    val snowOffHoldMin: Int = 180,
    /** Surfaces stay wet this long after the rain. */
    val wetHoldMin: Int = 30,
    /** Above this cloud cover a light haze appears. */
    val hazeCloudPct: Int = 80,
) {
    val snowOffHoldMs: Long get() = snowOffHoldMin * MINUTE_MS
    val wetHoldMs: Long get() = wetHoldMin * MINUTE_MS

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}

/** Foliage colours (linear RGB) from city.json `foliage`. Foliage in the scene is light grey; these tint it. */
data class FoliagePalette(
    val winter: Rgb,
    val spring: Rgb,
    val summer: Rgb,
    val autumnEarly: Rgb,
    val autumnLate: Rgb,
    val sakura: Rgb,
    val frost: Rgb,
) {
    companion object {
        /** The spec's palette, used for keys a city.json leaves out. */
        val DEFAULT_HEX = mapOf(
            "winter" to "#7A8B5C",
            "spring" to "#9CCB6A",
            "summer" to "#4F8A3A",
            "autumnEarly" to "#B8B04A",
            "autumnLate" to "#B5432C",
            "sakura" to "#F4B6C8",
            "frost" to "#DDE6EE",
        )

        fun fromHex(values: Map<String, String>): FoliagePalette {
            fun c(key: String) = Rgb.fromHex(values[key] ?: DEFAULT_HEX.getValue(key))
            return FoliagePalette(
                c("winter"), c("spring"), c("summer"), c("autumnEarly"), c("autumnLate"), c("sakura"), c("frost"),
            )
        }

        val DEFAULT: FoliagePalette by lazy { fromHex(emptyMap()) }
    }
}

/**
 * Filament fog for the two weather levels. Densities are per metre (city.json `fog`); the
 * maximum opacity keeps the block readable even in thick fog.
 */
data class FogConfig(
    val hazeDensity: Double = 0.002,
    val fogDensity: Double = 0.01,
    val hazeMaxOpacity: Float = 0.22f,
    val fogMaxOpacity: Float = 0.7f,
)

/** Everything city-specific the mapper and the mixer need besides the time-of-day presets. */
data class SceneConfig(
    val thresholds: SceneThresholds = SceneThresholds(),
    val foliage: FoliagePalette = FoliagePalette.DEFAULT,
    val fog: FogConfig = FogConfig(),
)
