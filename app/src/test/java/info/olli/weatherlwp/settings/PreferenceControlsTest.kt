package info.olli.weatherlwp.settings

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.materialswitch.MaterialSwitch
import info.olli.weatherlwp.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreferenceControlsTest {

    private lateinit var themedContext: Context

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
        val appThemed = ContextThemeWrapper(app, R.style.Theme_WeatherWall)
        themedContext = ContextThemeWrapper(appThemed, R.style.ThemeOverlay_WeatherWall_Preference)
    }

    private fun createHolderFor(layoutRes: Int, widgetLayoutRes: Int): PreferenceViewHolder {
        val inflater = LayoutInflater.from(themedContext)
        val itemView = inflater.inflate(layoutRes, FrameLayout(themedContext), false)
        val widgetFrame = itemView.findViewById<ViewGroup>(android.R.id.widget_frame)
        if (widgetFrame != null && widgetLayoutRes != 0) {
            inflater.inflate(widgetLayoutRes, widgetFrame, true)
        }
        val ctor = PreferenceViewHolder::class.java.getDeclaredConstructor(View::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(itemView)
    }

    @Test
    fun `SwitchPreferenceCompat binds MaterialSwitch and updates checked state visually`() {
        val prefManager = PreferenceManager(themedContext)
        val screen = prefManager.createPreferenceScreen(themedContext)
        val pref = SwitchPreferenceCompat(themedContext).apply {
            key = "pref_debug_logging"
            title = "Generate Debug Log"
            setDefaultValue(false)
        }
        screen.addPreference(pref)

        assertEquals(R.layout.pref_widget_material_switch, pref.widgetLayoutResource)
        val holder = createHolderFor(pref.layoutResource, pref.widgetLayoutResource)

        pref.onBindViewHolder(holder)
        val switchView = holder.findViewById(androidx.preference.R.id.switchWidget) as? MaterialSwitch
        assertNotNull("SwitchPreferenceCompat must find MaterialSwitch via switchWidget ID", switchView)
        assertFalse(switchView!!.isChecked)

        pref.isChecked = true
        pref.onBindViewHolder(holder)
        assertTrue("Switch widget must visually turn ON when preference is checked", switchView.isChecked)

        pref.isChecked = false
        pref.onBindViewHolder(holder)
        assertFalse("Switch widget must visually turn OFF when preference is unchecked", switchView.isChecked)
    }

    @Test
    fun `ToggleNavPreference syncs external pref changes and reverts rejected toggles`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(themedContext)
        prefs.edit().putBoolean("pref_weather_enabled", true).commit()

        val prefManager = PreferenceManager(themedContext)
        val screen = prefManager.createPreferenceScreen(themedContext)
        val pref = ToggleNavPreference(themedContext).apply {
            key = "pref_weather_enabled"
            setDefaultValue(true)
        }
        screen.addPreference(pref)

        val holder = createHolderFor(pref.layoutResource, pref.widgetLayoutResource)
        pref.onBindViewHolder(holder)
        val switchView = holder.findViewById(R.id.toggle_switch) as SwitchCompat
        assertTrue(switchView.isChecked)

        // External change (e.g., toggled on another tab) should be reflected on rebind
        prefs.edit().putBoolean("pref_weather_enabled", false).commit()
        pref.onBindViewHolder(holder)
        assertFalse(switchView.isChecked)

        // Rejected change listener must revert switch visually
        pref.setOnPreferenceChangeListener { _, _ -> false }
        switchView.isChecked = true
        assertFalse(switchView.isChecked)
        assertFalse(pref.isChecked())
    }

    @Test
    fun `DebugOverlayPreference initializes summary from persisted state and syncs external changes`() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(themedContext)
        prefs.edit().putBoolean("pref_debug_overlay_enabled", true).commit()

        val prefManager = PreferenceManager(themedContext)
        val screen = prefManager.createPreferenceScreen(themedContext)
        val pref = DebugOverlayPreference(themedContext).apply {
            key = "pref_debug_overlay_enabled"
            setDefaultValue(false)
        }
        screen.addPreference(pref)

        assertTrue(
            "Enabled debug overlay should show active summary, got: ${pref.summary}",
            pref.summary?.toString()?.startsWith("Showing") == true
        )

        val holder = createHolderFor(pref.layoutResource, pref.widgetLayoutResource)
        pref.onBindViewHolder(holder)
        val switchView = holder.findViewById(R.id.debug_overlay_switch) as SwitchCompat
        assertTrue(switchView.isChecked)

        // External toggle (e.g., long-press on preview) updates switch on rebind
        prefs.edit().putBoolean("pref_debug_overlay_enabled", false).commit()
        pref.onBindViewHolder(holder)
        assertFalse(switchView.isChecked)
    }
}
