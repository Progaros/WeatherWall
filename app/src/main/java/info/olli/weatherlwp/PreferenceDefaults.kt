package info.olli.weatherlwp

/**
 * Single source of truth for all preference default values.
 * 
 * WHY THIS EXISTS:
 * - Android preference XML files (pref_effects.xml, pref_scene.xml, etc.) require
 *   hardcoded android:defaultValue attributes
 * - Kotlin code that reads preferences also needs defaults in getInt()/getString() calls
 * - Having the same value in multiple places leads to drift and bugs
 * 
 * USAGE:
 * 1. Always use these constants in Kotlin when reading preferences:
 *    ```kotlin
 *    val value = prefs.getInt("pref_cloud_speed", PreferenceDefaults.CLOUD_SPEED)
 *    ```
 * 
 * 2. When adding new preferences:
 *    a. Add the default here first
 *    b. Use the constant in Kotlin code
 *    c. Copy the value to XML files (android:defaultValue="...")
 *    d. The PreferenceDefaultsTest will catch if they drift apart
 * 
 * NOTE: Android XML doesn't support integer resource references for SeekBarPreference
 * defaultValue, so we must keep XML defaults in sync manually. The test ensures this.
 */
object PreferenceDefaults {
    
    // === Parallax Settings ===
    const val PARALLAX_ENABLED = true
    const val PARALLAX_STRENGTH = 16  // 1-100%, log scale (subtle but responsive)
    const val PARALLAX_MAX_OFFSET = 30  // % of screen height (balanced depth vs edge coverage)
    const val PARALLAX_RETURN_SPEED = 47  // 0-100 (faster re-centering)
    const val PARALLAX_SMOOTHING = 35  // 0-100 (critically damped spring smoothing)
    const val PARALLAX_DEPTH = 70  // 0-100 (strong 3D layer separation)
    const val PARALLAX_PERSPECTIVE = 100  // 0-100
    const val PARALLAX_ASPECT_RATIO = 100  // 50-150
    const val PARALLAX_INVERT_X = false
    const val PARALLAX_INVERT_Y = true  // natural Y-axis for most devices
    const val PARALLAX_SENSOR_MODE = "gyroscope"  // smoother sensor input
    const val PARALLAX_EDGE_EASING = 10  // 0-100, slight slowdown near edges
    const val PARALLAX_RETURN_UNLOCKED = true  // true=fast return regardless of position
    
    // === Cloud Settings ===
    const val CLOUDS_ENABLED = true
    const val CLOUD_SPEED = 45  // 0-100, visible cloud movement
    const val CLOUD_OPACITY = 68  // 10-100, clearly visible clouds
    const val CLOUD_STRETCH = 300  // stretch factor
    const val CLOUD_DENSITY = 120  // 50-300
    
    // === Tree/Terrain Settings ===
    const val TREE_DENSITY = 40  // 0-200 (40 = moderate coverage, 100 = normal, 200 = dense)
    const val TREE_SPREAD = 50  // 0-100, horizontal spread/spacing of trees
    const val TREE_SPARSITY = 50  // 0-100, clearing frequency and gap size
    const val TREE_SIZE_RANDOMNESS = 30  // 0-100 (kept below the depth scaling so size still reads as distance)
    const val TREE_COLOR_VARIATION = 50  // 0-100 (moderate diversity)
    const val TREE_SWAY_SPEED = 100  // 0-300
    const val HILL_AMPLITUDE = 200  // 0-1000 (rolling hills)
    const val HILL_FREQUENCY = 100  // 25-200 (balanced hill pattern)
    const val TREE_SIZE = 100  // 25-200 %
    const val RANDOM_SEED = 693  // 1-999, scene layout seed
    const val WINTER_SNOW_COVERAGE = 25  // 0-100 %
    const val CELESTIAL_ARC_HEIGHT = 66  // % of maximum sun/moon arc
    const val TREE_WIDTH = 100  // 20-200 %
    const val TREE_SEGMENTS = 1  // 1-5 tiers per tree
    const val HILL_COUNT = 5  // 0-20 hill layers
    const val HILL_LOWER_START = 60  // 30-70 % (far hills start)
    const val HILL_UPPER_END = 95  // 60-100 % (near hills end)
    const val HILL_ROUGHNESS = 100  // 0-200
    const val HILL_DISTANCE = 0  // 0-100
    const val HILL_DEPTH_SPREAD = 100  // 0-100
    
    // === Sky Settings ===
    const val SUN_ENABLED = true
    const val MOON_ENABLED = true
    const val STARS_ENABLED = true
    const val STAR_BRIGHTNESS = 100  // 0-150 %
    const val CELESTIAL_SIZE = 100  // 25-200 %
    const val ATMOSPHERIC_HAZE = 100  // 0-200 %
    
    // === Mountain Settings ===
    const val MOUNTAIN_DENSITY = 50  // 0-100 (50 = normal)
    const val MOUNTAIN_HEIGHT = 100  // 25-200 (100% = normal scale)
    const val MOUNTAIN_WIDTH = 100   // 50-200 (100% = normal scale)
    const val MOUNTAIN_ROUGHNESS = 80  // 0-200
    const val MOUNTAIN_RIDGE_ROUGHNESS = 100  // 0-200
    const val MOUNTAIN_BOTTOM_OFFSET = 0  // -30 to 30
    
    // === Weather Settings ===
    const val WEATHER_ENABLED = true
    const val WEATHER_INTENSITY = 100  // 25-200 % precipitation intensity multiplier
    const val WEATHER_LAYERS = 3  // 1-5
    const val WEATHER_LAYER_SEPARATION = 30  // 0-100
    const val WEATHER_LAYER_DEPTH = 20  // 0-100
    const val WIND_MULTIPLIER = 200  // 0-300, wind effect strength %
    
    // === Seasonal Settings ===
    const val SEASONAL_ENABLED = true
    const val SEASON_TRANSITION_DAYS = 14  // 0-30, gradual season blending
    const val CHRISTMAS_ENABLED = true
    const val CHRISTMAS_INTERVAL = 1  // ±days around Dec 25 (tight window)
    const val NEWYEAR_ENABLED = true
    const val NEWYEAR_INTERVAL = 1  // ±days around Jan 1 (tight window)
    const val CN_NEWYEAR_ENABLED = false  // opt-in for Chinese New Year
    const val CN_NEWYEAR_INTERVAL = 0  // only on the day itself
    const val ST_PATRICKS_ENABLED = true
    const val ST_PATRICKS_INTERVAL = 0  // only on March 17
    const val RAINBOW_POSITION_X = 50  // 0-100
    const val RAINBOW_POSITION_Y = 65  // 0-100
    const val RAINBOW_SIZE = 40  // 10-120 %
    const val FIREWORK_FREQUENCY = 45  // 0-100
    const val FIREWORK_AMOUNT = 100  // 10-200, particles per explosion
    const val SHAKE_FIREWORKS_ENABLED = true
    const val SHAKE_FIREWORKS_COUNT = 50  // 5-200 rockets per shake
    const val SHAKE_SENSITIVITY = 12  // 0-100 (responsive without accidental triggers)
    const val SHAKE_DELAY_MS = 500  // 0-2000ms, delay after screen on to prevent pocket triggers
    
    // === Visual Settings ===
    const val NIGHT_SHADE_STRENGTH = 35  // 0-100
    const val VIGNETTE_ENABLED = false  // off by default, opt-in
    const val VIGNETTE_TOP_DISTANCE = 0      // 0-50
    const val VIGNETTE_TOP_FADE = 12         // 5-50
    const val VIGNETTE_TOP_ALPHA = 60        // 0-100
    const val VIGNETTE_BOTTOM_DISTANCE = 14  // 0-50
    const val VIGNETTE_BOTTOM_FADE = 23      // 5-50
    const val VIGNETTE_BOTTOM_ALPHA = 51     // 0-100
    const val VIGNETTE_LEFT_DISTANCE = 0     // 0-50
    const val VIGNETTE_LEFT_FADE = 20        // 5-50
    const val VIGNETTE_LEFT_ALPHA = 50       // 0-100
    const val VIGNETTE_RIGHT_DISTANCE = 0    // 0-50
    const val VIGNETTE_RIGHT_FADE = 20       // 5-50
    const val VIGNETTE_RIGHT_ALPHA = 50      // 0-100
    
    // === River Settings ===
    const val RIVER_ENABLED = false  // Off by default (opt-in)
    const val RIVER_STYLE = "wavy"   // "flat", "wavy", "reflective"
    const val RIVER_WIDTH = 40       // 0-100 (% of foreground terrain width)
    const val RIVER_OPACITY = 70     // 0-100
    const val RIVER_SPEED = 50       // 0-100 flow animation speed
    const val RIVER_DEPTH_LAYER = 30 // 0-100 which terrain layer (0=foreground)
    
    // === Lake Settings ===
    const val LAKE_ENABLED = false   // Off by default (opt-in)
    const val LAKE_POSITION = 50     // 0-100 horizontal placement
    const val LAKE_SIZE = 40         // 10-100 width percentage
    const val LAKE_DEPTH_LAYER = 40  // 0-100 which terrain layer
    const val LAKE_OPACITY = 75      // 0-100
    
    // === Seasonal Decoration Settings ===
    const val WEATHER_SNOW_ENABLED = true  // weather-driven snow accumulation
    const val SPRING_FLOWERS_ENABLED = true
    const val SPRING_FLOWER_DENSITY = 200  // 0-1000 total flowers
    const val SPRING_FLOWER_SPREAD = 50    // 0-100
    const val AUTUMN_GRASS_ENABLED = true
    const val AUTUMN_GRASS_INTENSITY = 50  // 0-100
    const val WINTER_SNOW_HILLS_ENABLED = true
    const val PINECONES_ENABLED = true
    const val PINECONE_DENSITY = 30  // 0-100
    const val FALLEN_LEAVES_ENABLED = true
    const val FALLEN_LEAVES_DENSITY = 50  // 0-100
    const val MUSHROOMS_ENABLED = true
    const val MUSHROOM_DENSITY = 12  // 0-100
    const val BERRIES_ENABLED = true
    const val BERRY_DENSITY = 30     // 0-100
    const val FROST_ENABLED = true   // Winter frost overlay
    
    // === Bush Settings ===
    const val BUSHES_ENABLED = true
    const val BUSH_DENSITY = 30      // 0-100 percentage
    const val BUSH_SIZE = 100        // 50-200 percentage scale
    
    // === Flower Cluster Settings ===
    const val FLOWER_CLUSTER_ENABLED = true    // Natural-looking grouped flower patches
    const val FLOWER_CLUSTER_DENSITY = 25      // 0-100: probability of a cell being a cluster center
    const val FLOWER_CLUSTER_RADIUS = 30       // 0-100: cluster scatter radius (world units scaled)
    const val FLOWER_CLUSTER_MIN_COUNT = 2     // 1-10: minimum flowers per cluster
    const val FLOWER_CLUSTER_MAX_COUNT = 5     // 2-20: maximum flowers per cluster
    const val FLOWER_CLUSTER_FALLOFF = 50      // 0-100: 0=uniform disk, 100=strong smoothstep falloff
    const val FLOWER_CLUSTER_NOISE = 30        // 0-100: noise-based displacement within cluster
    
    // === Mushroom Cluster Settings ===
    const val MUSHROOM_CLUSTER_ENABLED = false  // Off by default (preserves existing placement)
    const val MUSHROOM_CLUSTER_DENSITY = 30     // 0-100: probability of a cell being a cluster center
    const val MUSHROOM_CLUSTER_RADIUS = 25      // 0-100: cluster scatter radius (world units scaled)
    const val MUSHROOM_CLUSTER_MIN_COUNT = 2    // 1-10: minimum mushrooms per cluster
    const val MUSHROOM_CLUSTER_MAX_COUNT = 5    // 2-15: maximum mushrooms per cluster
    const val MUSHROOM_CLUSTER_FALLOFF = 50     // 0-100: 0=uniform disk, 100=strong smoothstep falloff
    const val MUSHROOM_CLUSTER_NOISE = 30       // 0-100: noise-based displacement within cluster
    
    // === Foliage Accumulation Settings ===
    const val FOLIAGE_UNDER_TREE_BIAS = 60      // 0-100: probability boost for placing leaves near trees
    const val FOLIAGE_MATCHING_TREE_BIAS = 80   // 0-100: extra bias when tree type matches (leaf trees)
    const val FOLIAGE_WIND_SCATTER_STRENGTH = 40 // 0-100: how far wind pushes foliage from trees
    const val FOLIAGE_WIND_DIRECTION = 0         // 0-360: wind scatter direction in degrees
    const val FOLIAGE_RANDOM_SCATTER = 30        // 0-100: random scatter radius around placement point
    
    // === Tree Type Settings ===
    const val LEAF_TREE_RATIO = 50   // 0-100: percentage of deciduous trees (0=all needle, 100=all leaf)
    
    // === Debug Settings ===
    const val DEBUG_ENABLED = false  // simulation mode (pref_debug_enabled)
    const val TERRAIN_SEASON = "auto"  // simulation terrain season override
    const val DEBUG_OVERLAY_ENABLED = false
    const val DEBUG_FRAME_TIMING = false
    
    // === Idle Mode Settings ===
    const val IDLE_ENABLED = true
    const val IDLE_TIMEOUT = "5"  // seconds (as String for ListPreference)
    const val IDLE_FPS = 20  // 5-20 (higher idle FPS for smoother idle)
    const val MAX_FPS = "60" // 15, 20, 30, 45, 60 (as String for ListPreference)
}
