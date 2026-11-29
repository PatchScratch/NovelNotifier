/*
 * Written for the JVM port (see PORT.md), not part of Readium's own tests.
 *
 * Android ships its own org.json; the JVM uses the reference implementation, and the two
 * do not behave the same. These pin the differences, so a reader of this suite meets them
 * as facts and not as surprises. If one of them starts failing, the library changed and
 * PORT.md should change with it.
 */
@file:OptIn(InternalReadiumApi::class)

package org.readium.r2.shared

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.json.JSONObject
import org.junit.Test
import org.readium.r2.shared.extensions.toMap as toMapSkippingNulls
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Properties

class OrgJsonOnJvmTest {

    @Test
    fun `a decimal is parsed as a BigDecimal, where Android gives a Double`() {
        assertIs<java.math.BigDecimal>(JSONObject("{'value': 4.65}").get("value"))
        // Integers are an Int or a Long, as on Android.
        assertIs<Int>(JSONObject("{'n': 42}").get("n"))
        assertIs<Long>(JSONObject("{'n': 12345678901}").get("n"))
        // Read through `optDouble`, and the class does not matter. This is what Readium does.
        assertEquals(4.65, JSONObject("{'value': 4.65}").optDouble("value"), 0.0)
    }

    @Test
    fun `a JSON null is dropped from the free-form maps, as on Android`() {
        val json = JSONObject("{'kept': 'x', 'dropped': null}")

        // The reference library's own `toMap()` member keeps the null ...
        val member: Map<String, Any> = json.toMap()
        assertEquals(setOf("kept", "dropped"), member.keys)
        assertNull(member["dropped"])

        // ... and Readium's extension of the same name leaves the key out. On the JVM the
        // member takes precedence wherever the call is written `json.toMap()`, so Readium's
        // call sites import the extension under another name to stay as on Android.
        assertEquals(mapOf("kept" to "x"), json.toMapSkippingNulls())

        // Which is what they do: no null ever sits in these maps.
        assertEquals(mapOf("kept" to "x"), Properties.fromJSON(json)!!.otherProperties)
        assertEquals(mapOf("kept" to "x"), Locator.Locations.fromJSON(json)!!.otherLocations)
    }

    @Test
    fun `keys do not come back in the order of the document`() {
        // Android keeps that order. The reference implementation keeps its own; today, for
        // this input, it is `a z m`.
        val keys = JSONObject("{'z': 1, 'a': 2, 'm': 3}").keys().asSequence().toList()
        assertEquals(setOf("z", "a", "m"), keys.toSet())
        assertFalse(keys == listOf("z", "a", "m"))
    }
}
