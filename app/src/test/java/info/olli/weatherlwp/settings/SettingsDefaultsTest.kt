package info.olli.weatherlwp.settings

import androidx.preference.PreferenceManager
import android.content.Context
import info.olli.weatherlwp.PreferenceDefaults
import info.olli.weatherlwp.rendering.events.EventSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsDefaultsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun `defaults from every preference screen are seeded`() {
        SettingsResetManager.ensureDefaults(context)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)

        assertEquals(PreferenceDefaults.RANDOM_SEED, prefs.getInt("pref_random_seed", -1))
        assertEquals(PreferenceDefaults.TREE_SIZE, prefs.getInt("pref_tree_size", -1))
        assertEquals(PreferenceDefaults.WINTER_SNOW_COVERAGE, prefs.getInt("pref_winter_snow_coverage", -1))
        assertEquals(PreferenceDefaults.CELESTIAL_ARC_HEIGHT, prefs.getInt("pref_celestial_arc_height", -1))
        assertEquals(PreferenceDefaults.SHAKE_SENSITIVITY, prefs.getInt("pref_shake_sensitivity", -1))
        // Newly exposed and advanced sub-screen defaults
        assertEquals(PreferenceDefaults.RIVER_DEPTH_LAYER, prefs.getInt("pref_river_depth", -1))
        assertEquals(PreferenceDefaults.FLOWER_CLUSTER_DENSITY, prefs.getInt("pref_flower_cluster_density", -1))
        assertEquals(PreferenceDefaults.MUSHROOM_CLUSTER_RADIUS, prefs.getInt("pref_mushroom_cluster_radius", -1))
        assertEquals(PreferenceDefaults.FOLIAGE_UNDER_TREE_BIAS, prefs.getInt("pref_foliage_under_tree_bias", -1))
        assertEquals(PreferenceDefaults.STARS_ENABLED, prefs.getBoolean("pref_stars_enabled", false))
        assertEquals(PreferenceDefaults.STAR_BRIGHTNESS, prefs.getInt("pref_star_brightness", -1))
        assertEquals(PreferenceDefaults.ATMOSPHERIC_HAZE, prefs.getInt("pref_atmospheric_haze", -1))
        assertEquals(PreferenceDefaults.WEATHER_INTENSITY, prefs.getInt("pref_weather_intensity", -1))
        for (spec in EventSpec.entries) {
            assertTrue("Missing XML default for ${spec.prefKey}", prefs.getBoolean(spec.prefKey, false))
        }
    }

    @Test
    fun `every XmlPreferenceFragment navigation target resolves to a valid XML resource`() {
        val xmlDir = java.io.File("src/main/res/xml")
        val extraRegex = """<extra\s+android:name="xml"\s+android:value="([^"]+)"\s*/>""".toRegex()
        val xmlFiles = xmlDir.listFiles { f -> f.name.startsWith("pref_") && f.extension == "xml" }.orEmpty()
        assertTrue("Expected preference XML files", xmlFiles.isNotEmpty())

        val referenced = mutableSetOf<String>()
        for (file in xmlFiles) {
            for (match in extraRegex.findAll(file.readText())) {
                referenced.add(match.groupValues[1])
            }
        }
        assertTrue("Expected XmlPreferenceFragment targets", referenced.isNotEmpty())

        for (target in referenced) {
            val resId = context.resources.getIdentifier(target, "xml", context.packageName)
            assertTrue("XML target '$target' does not exist in res/xml", resId != 0)
        }
    }

    @Test
    fun `importFromText restores valid settings and prunes obsolete keys`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        // Seed an old obsolete key in existing prefs
        prefs.edit().putString("pref_cloud_render_mode", "cached").commit()

        val exportText = """
            # WeatherWall Settings Export
            pref_random_seed = 123  # Int
            pref_river_enabled = true  # Boolean
            pref_max_fps = "60"  # String
            pref_debug_overlay_items = [clouds, fps]  # StringSet
            pref_cloud_render_mode = "cached"  # String
            pref_vignette_bottom_size = 27  # Int
            trigger_spawn_event_time_preview = 1790767782430  # Long
        """.trimIndent()

        val result = SettingsExporter.importFromText(context, exportText)

        assertEquals(4, result.importedCount)
        assertEquals(
            listOf("pref_cloud_render_mode", "pref_vignette_bottom_size", "trigger_spawn_event_time_preview"),
            result.skippedKeys
        )
        assertEquals(123, prefs.getInt("pref_random_seed", -1))
        assertTrue(prefs.getBoolean("pref_river_enabled", false))
        assertEquals("60", prefs.getString("pref_max_fps", ""))
        assertEquals(setOf("clouds", "fps"), prefs.getStringSet("pref_debug_overlay_items", emptySet()))
        assertTrue("Obsolete key must be removed on import", !prefs.contains("pref_cloud_render_mode"))
        assertTrue("Obsolete vignette key must not be imported", !prefs.contains("pref_vignette_bottom_size"))
    }

    @Test
    fun `existing values are never overwritten`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putInt("pref_random_seed", 7).putInt("pref_tree_size", 150).commit()

        SettingsResetManager.ensureDefaults(context)

        assertEquals(7, prefs.getInt("pref_random_seed", -1))
        assertEquals(150, prefs.getInt("pref_tree_size", -1))
    }

    @Test
    fun `reset restores defaults`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putInt("pref_random_seed", 7).commit()

        SettingsResetManager.resetAllToDefaults(context)

        assertEquals(PreferenceDefaults.RANDOM_SEED, prefs.getInt("pref_random_seed", -1))
    }

    @Test
    fun `ensureDefaults after reset preserves user changes and version marker`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        SettingsResetManager.resetAllToDefaults(context)

        // User changes a setting after reset; subsequent ensureDefaults must not overwrite it.
        prefs.edit().putInt("pref_random_seed", 42).commit()
        SettingsResetManager.ensureDefaults(context)

        assertEquals(42, prefs.getInt("pref_random_seed", -1))
        assertEquals(info.olli.weatherlwp.BuildConfig.VERSION_CODE, prefs.getInt("prefs_defaults_version", -1))
    }

    @Test
    fun `ensureDefaults re-seeds missing keys on version upgrade without touching existing values`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        // Simulate an older app version with one user-customized preference and missing newer keys.
        prefs.edit()
            .putInt("prefs_defaults_version", info.olli.weatherlwp.BuildConfig.VERSION_CODE - 1)
            .putInt("pref_random_seed", 99)
            .commit()

        SettingsResetManager.ensureDefaults(context)

        assertEquals(99, prefs.getInt("pref_random_seed", -1))
        assertEquals(PreferenceDefaults.TREE_SIZE, prefs.getInt("pref_tree_size", -1))
        assertEquals(info.olli.weatherlwp.BuildConfig.VERSION_CODE, prefs.getInt("prefs_defaults_version", -1))
    }
}
