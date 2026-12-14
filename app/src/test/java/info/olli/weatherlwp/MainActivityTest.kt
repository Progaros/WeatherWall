package info.olli.weatherlwp

import android.app.WallpaperInfo
import android.app.WallpaperManager
import android.view.View
import androidx.preference.Preference
import info.olli.weatherlwp.settings.SceneSettingsFragment
import info.olli.weatherlwp.settings.XmlPreferenceFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Lifecycle and navigation tests for [MainActivity], including configuration-change restoration
 * of sub-settings detail fragments.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [MainActivityTest.StubShadowWallpaperManager::class])
class MainActivityTest {

    /** Avoids Robolectric 4.17 ShadowWallpaperManager's API-36 WallpaperDescription linkage issue on SDK 34. */
    @Implements(WallpaperManager::class)
    class StubShadowWallpaperManager {
        @Implementation
        fun getWallpaperInfo(which: Int): WallpaperInfo? = null

        @Implementation
        fun getWallpaperInfo(): WallpaperInfo? = null
    }

    @Test
    fun `activity starts showing main settings tabs and hides detail container`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.view_pager).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.bottom_nav).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.settings_detail_container).visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `recreating activity while sub-settings fragment is open restores detail view and title`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val pref = Preference(activity).apply {
            title = "Trees"
            fragment = XmlPreferenceFragment::class.java.name
            extras.putString("xml", "pref_scene_trees")
        }
        val caller = SceneSettingsFragment()
        activity.onPreferenceStartFragment(caller, pref)
        activity.supportFragmentManager.executePendingTransactions()

        assertEquals(View.GONE, activity.findViewById<View>(R.id.view_pager).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.settings_detail_container).visibility)
        assertEquals("Trees", activity.supportActionBar?.title?.toString())

        // Simulate configuration change (rotation / theme change)
        controller.recreate()
        val recreated = controller.get()
        recreated.supportFragmentManager.executePendingTransactions()

        assertEquals(View.GONE, recreated.findViewById<View>(R.id.view_pager).visibility)
        assertEquals(View.GONE, recreated.findViewById<View>(R.id.bottom_nav).visibility)
        assertEquals(View.VISIBLE, recreated.findViewById<View>(R.id.settings_detail_container).visibility)
        assertEquals("Trees", recreated.supportActionBar?.title?.toString())
        assertNotNull(recreated.supportFragmentManager.findFragmentById(R.id.settings_detail_container))

        controller.pause().stop().destroy()
    }
}
