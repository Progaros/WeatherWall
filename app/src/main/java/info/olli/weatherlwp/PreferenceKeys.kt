package info.olli.weatherlwp

/**
 * Centralized SharedPreferences key constants shared across XML preference screens and Kotlin code.
 *
 * Pair with [PreferenceDefaults] to keep key names and default values consistent.
 * Every constant defined here is validated against `res/xml/pref_*.xml` by unit tests.
 */
object PreferenceKeys {
    // === System & Performance ===
    const val DAYNIGHT_ENABLED = "pref_daynight_enabled"
    const val USE_BREEZY_WEATHER = "pref_use_breezy_weather"
    const val MAX_FPS = "pref_max_fps"
    const val IDLE_MODE_ENABLED = "pref_idle_mode_enabled"
    const val IDLE_FPS = "pref_idle_fps"
    const val IDLE_TIMEOUT = "pref_idle_timeout"
    const val DEBUG_ENABLED = "pref_debug_enabled"
    const val DEBUG_OVERLAY_ENABLED = "pref_debug_overlay_enabled"
    const val RESET_DEFAULTS = "pref_reset_defaults"

    // === Scene & Layout ===
    const val RANDOM_SEED = "pref_random_seed"
    const val HILL_COUNT = "pref_hill_count"
    const val TREE_DENSITY = "pref_tree_density"
    const val MOUNTAIN_DENSITY = "pref_mountain_density"

    // === Effects ===
    const val PARALLAX_ENABLED = "pref_parallax_enabled"
    const val CLOUDS_ENABLED = "pref_clouds_enabled"
    const val WEATHER_ENABLED = "pref_weather_enabled"
    const val VIGNETTE_ENABLED = "pref_vignette_enabled"
    const val RIVER_ENABLED = "pref_river_enabled"
    const val LAKE_ENABLED = "pref_lake_enabled"

    // === Events & Seasonal ===
    const val EVENTS_ENABLED = "pref_events_enabled"
    const val EVENT_FREQUENCY = "pref_event_frequency"
    const val SEASONAL_ENABLED = "pref_seasonal_enabled"
    const val SHAKE_FIREWORKS_ENABLED = "pref_shake_fireworks_enabled"

    /** All XML-backed keys declared in this object (used by XML parity tests). */
    val ALL_XML_KEYS: Set<String> = setOf(
        DAYNIGHT_ENABLED, USE_BREEZY_WEATHER, MAX_FPS, IDLE_MODE_ENABLED, IDLE_FPS,
        IDLE_TIMEOUT, DEBUG_ENABLED, DEBUG_OVERLAY_ENABLED, RESET_DEFAULTS,
        RANDOM_SEED, HILL_COUNT, TREE_DENSITY, MOUNTAIN_DENSITY,
        PARALLAX_ENABLED, CLOUDS_ENABLED, WEATHER_ENABLED, VIGNETTE_ENABLED,
        RIVER_ENABLED, LAKE_ENABLED, EVENTS_ENABLED, EVENT_FREQUENCY,
        SEASONAL_ENABLED, SHAKE_FIREWORKS_ENABLED
    )
}
