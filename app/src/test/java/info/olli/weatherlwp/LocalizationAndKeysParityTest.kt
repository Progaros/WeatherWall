package info.olli.weatherlwp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards parity across:
 * 1. [PreferenceKeys.ALL_XML_KEYS] vs keys declared in `res/xml/pref_*.xml`.
 * 2. English (`values/strings.xml`) vs German (`values-de/strings.xml`) string keys.
 * 3. English (`values/arrays.xml`) vs German (`values-de/arrays.xml`) translatable arrays
 *    (excluding locale-independent `*_values` machine-value arrays).
 */
class LocalizationAndKeysParityTest {

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.first { it.isDirectory }
    }

    private fun parseElementMap(file: File, tagName: String): Map<String, Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName(tagName)
        val map = LinkedHashMap<String, Element>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            if (name.isNotEmpty()) map[name] = el
        }
        return map
    }

    @Test
    fun `every PreferenceKeys constant exists in res xml preference screens`() {
        val xmlDir = File(resDir(), "xml")
        val keyRegex = """android:key="([^"]+)"""".toRegex()
        val allXmlKeys = xmlDir.listFiles { f -> f.name.startsWith("pref_") && f.extension == "xml" }
            .orEmpty()
            .flatMap { f -> keyRegex.findAll(f.readText()).map { it.groupValues[1] } }
            .toSet()

        assertTrue("Expected preference XML keys", allXmlKeys.isNotEmpty())
        val missing = PreferenceKeys.ALL_XML_KEYS - allXmlKeys
        assertEquals("PreferenceKeys entries missing from XML", emptySet<String>(), missing)
    }

    @Test
    fun `English and German strings xml have identical key sets`() {
        val en = parseElementMap(File(resDir(), "values/strings.xml"), "string").keys
        val de = parseElementMap(File(resDir(), "values-de/strings.xml"), "string").keys

        val missingInDe = en - de
        val extraInDe = de - en
        assertEquals("Keys missing in values-de/strings.xml", emptySet<String>(), missingInDe)
        assertEquals("Extra keys in values-de/strings.xml", emptySet<String>(), extraInDe)
    }

    @Test
    fun `English and German translatable string-arrays match in keys and item counts`() {
        val enArrays = parseElementMap(File(resDir(), "values/arrays.xml"), "string-array")
            .filterKeys { !it.endsWith("_values") }
        val deArrays = parseElementMap(File(resDir(), "values-de/arrays.xml"), "string-array")
            .filterKeys { !it.endsWith("_values") }

        assertEquals("Translatable array names differ between en and de", enArrays.keys, deArrays.keys)

        for ((name, enEl) in enArrays) {
            val deEl = deArrays.getValue(name)
            val enCount = enEl.getElementsByTagName("item").length
            val deCount = deEl.getElementsByTagName("item").length
            assertEquals("Array '$name' item count mismatch between en and de", enCount, deCount)
        }
    }
}
