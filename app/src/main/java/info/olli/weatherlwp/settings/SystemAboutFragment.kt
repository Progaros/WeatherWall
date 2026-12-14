package info.olli.weatherlwp.settings

import android.app.WallpaperManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import info.olli.weatherlwp.BuildConfig
import info.olli.weatherlwp.DebugTracer
import info.olli.weatherlwp.R
import info.olli.weatherlwp.WeatherWallApp
import info.olli.weatherlwp.wallpaper.WeatherWallpaper
import info.olli.weatherlwp.weather.WeatherRepository

/**
 * Sub-screen for About & Debug settings.
 * Includes click handlers for version, debug logging, weather data, etc.
 */
class SystemAboutFragment : StyledPreferenceFragment() {
    
    // Easter egg: rapid version clicks
    private var versionClickCount = 0
    private var firstClickTime = 0L
    
    private val easterEggMessages = arrayOf(
        "\uD83C\uDF24\uFE0F You found the weather wizard!",
        "\uD83C\uDF08 Somewhere over the rainbow...",
        "\u26C8\uFE0F Thunder and lightning, very very frightening!",
        "\uD83C\uDF27\uFE0F It's raining code!",
        "\u2744\uFE0F Let it snow, let it snow, let it snow!",
        "\uD83C\uDF1E Here comes the sun, doo-doo-doo-doo",
    )
    
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_system_about, rootKey)
        
        // Version info
        findPreference<Preference>("pref_version")?.apply {
            summary = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            setOnPreferenceClickListener {
                val now = System.currentTimeMillis()
                
                // Reset counter if >2s since first click
                if (now - firstClickTime > 2000L) {
                    versionClickCount = 0
                    firstClickTime = now
                }
                versionClickCount++
                
                if (versionClickCount > 3) {
                    // Easter egg!
                    val msg = easterEggMessages[(now % easterEggMessages.size).toInt()]
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    versionClickCount = 0
                } else {
                    // Normal: copy version
                    val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("Version", summary)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(context, R.string.toast_version_copied, Toast.LENGTH_SHORT).show()
                }
                true
            }
        }
        
        // Check Breezy Weather connection
        findPreference<Preference>("pref_check_breezy")?.setOnPreferenceClickListener {
            checkBreezyConnection()
            true
        }
        
        // Copy weather data to clipboard
        findPreference<Preference>("pref_copy_weather_data")?.setOnPreferenceClickListener {
            copyWeatherDataToClipboard()
            true
        }
        
        // Debug logging toggle
        findPreference<SwitchPreferenceCompat>("pref_debug_logging")?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as Boolean
                if (enabled) {
                    DebugTracer.enable()
                    Toast.makeText(context, R.string.toast_debug_tracing_enabled, Toast.LENGTH_SHORT).show()
                } else {
                    DebugTracer.disableAndCopy(requireContext())
                }
                true
            }
            isChecked = DebugTracer.isEnabled()
        }
        
        // Copy all settings to clipboard
        findPreference<Preference>("pref_copy_settings")?.setOnPreferenceClickListener {
            copyAllSettingsToClipboard()
            true
        }

        // Import settings from clipboard (pruning obsolete/unknown keys)
        findPreference<Preference>("pref_import_settings")?.setOnPreferenceClickListener {
            importSettingsFromClipboard()
            true
        }

        // Copy last crash log to clipboard (if any)
        findPreference<Preference>("pref_copy_crash_log")?.setOnPreferenceClickListener {
            copyLastCrashLogToClipboard()
            true
        }
        
        // Preview wallpaper
        findPreference<Preference>("pref_preview")?.setOnPreferenceClickListener {
            openWallpaperPreview()
            true
        }
    }
    
    private fun checkBreezyConnection() {
        val context = requireContext()
        val isFresh = WeatherRepository.isDataFresh(context)
        val weather = WeatherRepository.getWeatherType(context)
        val wind = WeatherRepository.getNormalizedWindStrength(context)
        
        val message = if (isFresh) {
            getString(R.string.toast_breezy_connected, weather.toString(), (wind * 100).toInt())
        } else {
            getString(R.string.toast_breezy_no_data)
        }
        
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
    
    private fun copyWeatherDataToClipboard() {
        val context = requireContext()
        val rawJson = WeatherRepository.getRawJson(context)
        
        if (rawJson != null) {
            val prettyJson = try {
                org.json.JSONObject(rawJson).toString(2)
            } catch (e: Exception) {
                rawJson
            }
            
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("Weather Data", prettyJson)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(context, R.string.toast_weather_data_copied, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, R.string.toast_no_weather_data, Toast.LENGTH_LONG).show()
        }
    }
    
    private fun copyAllSettingsToClipboard() {
        val context = requireContext()
        val export = SettingsExporter.export(context)
        WeatherWallApp.copyToClipboard(context, export, "WeatherWall Settings")
        Toast.makeText(context, R.string.toast_settings_copied, Toast.LENGTH_SHORT).show()
    }

    private fun importSettingsFromClipboard() {
        val context = requireContext()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()

        if (clipText.isNullOrBlank()) {
            Toast.makeText(context, R.string.toast_import_clipboard_empty, Toast.LENGTH_SHORT).show()
            return
        }

        val preview = SettingsExporter.previewImport(context, clipText)
        if (preview.importedCount == 0) {
            Toast.makeText(context, R.string.toast_import_no_valid_settings, Toast.LENGTH_LONG).show()
            return
        }

        val message = if (preview.skippedKeys.isNotEmpty()) {
            getString(
                R.string.import_settings_message_with_skipped,
                preview.importedCount,
                preview.skippedKeys.size
            )
        } else {
            getString(R.string.import_settings_message, preview.importedCount)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.import_settings_title)
            .setMessage(message)
            .setPositiveButton(R.string.import_settings_confirm) { _, _ ->
                val result = SettingsExporter.importFromText(context, clipText)
                val toastText = if (result.skippedKeys.isNotEmpty()) {
                    getString(
                        R.string.toast_settings_imported_with_skipped,
                        result.importedCount,
                        result.skippedKeys.size
                    )
                } else {
                    getString(R.string.toast_settings_imported, result.importedCount)
                }
                Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
                activity?.recreate()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun copyLastCrashLogToClipboard() {
        val context = requireContext()
        val log = WeatherWallApp.loadCrashLogFromFile(context) ?: WeatherWallApp.getLastCrashLog()
        if (log != null) {
            WeatherWallApp.copyToClipboard(context, log, "WeatherWall Crash Log")
            Toast.makeText(context, R.string.toast_crash_log_copied, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, R.string.toast_no_crash_log, Toast.LENGTH_SHORT).show()
        }
    }
    
    private fun openWallpaperPreview() {
        try {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            intent.putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(requireContext(), WeatherWallpaper::class.java)
            )
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, R.string.toast_preview_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
