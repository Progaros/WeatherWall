package info.olli.weatherlwp.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * Exports and imports SharedPreferences using a human-readable clipboard format.
 *
 * Output is sorted alphabetically, with type annotations (`# Int`, `# Boolean`, etc.)
 * so exported snapshots can be pasted back via [importFromText] while pruning obsolete keys.
 */
object SettingsExporter {

    data class ParseResult(
        val entries: Map<String, Any>,
        val invalidLines: Int
    )

    data class ImportResult(
        val importedCount: Int,
        val skippedKeys: List<String>,
        val invalidLines: Int
    )

    private val TYPE_SUFFIX_REGEX = """\s+#\s+(Boolean|Int|Long|Float|String|StringSet)\s*$""".toRegex()

    /**
     * Reads every entry in the default SharedPreferences and returns a
     * human-readable, sorted, one-line-per-pref dump.
     *
     * Example output:
     * ```
     * # WeatherWall Settings Export
     * pref_cloud_speed = 5          # Int
     * pref_parallax_enabled = true  # Boolean
     * pref_parallax_sensor_mode = "gyroscope"  # String
     * ```
     */
    fun export(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return export(prefs)
    }

    /**
     * Overload that accepts a [SharedPreferences] directly (makes testing easy).
     */
    fun export(prefs: SharedPreferences): String {
        val all = prefs.all  // Map<String, Any?>
        if (all.isEmpty()) return "# WeatherWall Settings Export\n# (no preferences stored)"

        val lines = all.entries
            .sortedBy { it.key }
            .mapNotNull { (key, value) -> formatEntry(key, value) }

        return buildString {
            appendLine("# WeatherWall Settings Export")
            lines.forEach { appendLine(it) }
        }.trimEnd()
    }

    /**
     * Format a single preference entry as `key = value  # Type`.
     * Strings are quoted so they are unambiguous in the output.
     */
    internal fun formatEntry(key: String, value: Any?): String? {
        if (value == null) return null

        return when (value) {
            is Boolean -> "$key = $value  # Boolean"
            is Int     -> "$key = $value  # Int"
            is Long    -> "$key = $value  # Long"
            is Float   -> "$key = $value  # Float"
            is String  -> "$key = \"${escapeString(value)}\"  # String"
            is Set<*>  -> {
                val items = value.filterIsInstance<String>()
                    .sorted()
                    .joinToString(", ") { "\"${escapeString(it)}\"" }
                "$key = [$items]  # StringSet"
            }
            else       -> "$key = $value  # ${value::class.simpleName}"
        }
    }

    /**
     * Escape characters that would otherwise break the `key = "value"` line format:
     * backslash, double-quote, and CR/LF. Backslash is escaped first so the later
     * replacements are not double-escaped.
     */
    private fun escapeString(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")

    /**
     * Parses a WeatherWall settings export back into typed key-value pairs.
     * Supports both quoted `["a", "b"]` and legacy unquoted `[a, b]` StringSet lines.
     */
    fun parse(text: String): ParseResult {
        val entries = LinkedHashMap<String, Any>()
        var invalidLines = 0

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            val typeMatch = TYPE_SUFFIX_REGEX.find(line)
            if (typeMatch == null) {
                invalidLines++
                continue
            }
            val typeName = typeMatch.groupValues[1]
            val body = line.substring(0, typeMatch.range.first).trimEnd()

            val eqIdx = body.indexOf('=')
            if (eqIdx <= 0) {
                invalidLines++
                continue
            }
            val key = body.substring(0, eqIdx).trim()
            val rawValue = body.substring(eqIdx + 1).trim()
            if (key.isEmpty()) {
                invalidLines++
                continue
            }

            val parsed: Any? = when (typeName) {
                "Boolean" -> when (rawValue) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
                "Int" -> rawValue.toIntOrNull()
                "Long" -> rawValue.toLongOrNull()
                "Float" -> rawValue.toFloatOrNull()
                "String" -> parseQuotedString(rawValue)
                "StringSet" -> parseStringSet(rawValue)
                else -> null
            }

            if (parsed != null) {
                entries[key] = parsed
            } else {
                invalidLines++
            }
        }

        return ParseResult(entries, invalidLines)
    }

    /**
     * Previews what [importFromText] would import and which obsolete/unknown keys would be skipped,
     * without modifying stored preferences.
     */
    fun previewImport(context: Context, text: String): ImportResult {
        val allowed = SettingsResetManager.knownPreferenceKeys(context)
        val parsed = parse(text)
        val skipped = parsed.entries.keys.filter { it !in allowed }.sorted()
        val imported = parsed.entries.size - skipped.size
        return ImportResult(imported, skipped, parsed.invalidLines)
    }

    /**
     * Clears stored preferences, restores current XML defaults, and applies all valid
     * entries from [text] — automatically deleting any obsolete or unknown keys.
     */
    fun importFromText(context: Context, text: String): ImportResult {
        val allowed = SettingsResetManager.knownPreferenceKeys(context)
        val parsed = parse(text)
        val accepted = parsed.entries.filterKeys { it in allowed }
        val skipped = parsed.entries.keys.filter { it !in allowed }.sorted()
        if (accepted.isEmpty()) {
            return ImportResult(0, skipped, parsed.invalidLines)
        }
        SettingsResetManager.resetAllToDefaults(context)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        writeEntries(prefs, accepted)
        return ImportResult(accepted.size, skipped, parsed.invalidLines)
    }

    /**
     * Overload operating directly on a [SharedPreferences] instance (for unit testing).
     * When [clearFirst] is true, existing keys are cleared before writing accepted entries.
     */
    fun import(
        prefs: SharedPreferences,
        text: String,
        allowedKeys: Set<String>? = null,
        clearFirst: Boolean = true
    ): ImportResult {
        val parsed = parse(text)
        val accepted = if (allowedKeys != null) {
            parsed.entries.filterKeys { it in allowedKeys }
        } else {
            parsed.entries
        }
        val skipped = if (allowedKeys != null) {
            parsed.entries.keys.filter { it !in allowedKeys }.sorted()
        } else {
            emptyList()
        }
        if (accepted.isEmpty()) {
            return ImportResult(0, skipped, parsed.invalidLines)
        }
        prefs.edit(commit = true) {
            if (clearFirst) clear()
            putEntries(accepted)
        }
        return ImportResult(accepted.size, skipped, parsed.invalidLines)
    }

    private fun writeEntries(prefs: SharedPreferences, entries: Map<String, Any>) {
        prefs.edit(commit = true) {
            putEntries(entries)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun SharedPreferences.Editor.putEntries(entries: Map<String, Any>) {
        for ((key, value) in entries) {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is String -> putString(key, value)
                is Set<*> -> putStringSet(key, value as Set<String>)
            }
        }
    }

    private fun parseQuotedString(raw: String): String? {
        if (raw.length < 2 || raw.first() != '"' || raw.last() != '"') return null
        return unescapeString(raw.substring(1, raw.length - 1))
    }

    private fun unescapeString(escaped: String): String {
        val sb = StringBuilder(escaped.length)
        var i = 0
        while (i < escaped.length) {
            val c = escaped[i]
            if (c == '\\' && i + 1 < escaped.length) {
                when (escaped[i + 1]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> {
                        sb.append('\\')
                        sb.append(escaped[i + 1])
                    }
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseStringSet(raw: String): Set<String>? {
        if (raw.length < 2 || raw.first() != '[' || raw.last() != ']') return null
        val inner = raw.substring(1, raw.length - 1).trim()
        if (inner.isEmpty()) return emptySet()

        // Current format: quoted items ["a", "b, c"]
        if (inner.startsWith("\"")) {
            val result = LinkedHashSet<String>()
            var i = 0
            while (i < inner.length) {
                while (i < inner.length && (inner[i] == ' ' || inner[i] == ',')) i++
                if (i >= inner.length) break
                if (inner[i] != '"') return null
                i++ // skip opening quote
                val item = StringBuilder()
                var closed = false
                while (i < inner.length) {
                    val c = inner[i]
                    if (c == '\\' && i + 1 < inner.length) {
                        item.append(c).append(inner[i + 1])
                        i += 2
                    } else if (c == '"') {
                        closed = true
                        i++
                        break
                    } else {
                        item.append(c)
                        i++
                    }
                }
                if (!closed) return null
                result.add(unescapeString(item.toString()))
            }
            return result
        }

        // Legacy unquoted format: [clouds, events, fps]
        return inner.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
    }
}
