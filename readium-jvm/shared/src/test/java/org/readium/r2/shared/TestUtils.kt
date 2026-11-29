/*
 * Module: r2-shared-kotlin
 * Developers: Mickaël Menu
 *
 * Copyright (c) 2020. Readium Foundation. All rights reserved.
 * Use of this source code is governed by a BSD-style license which is detailed in the
 * LICENSE file present in the project repository where this source code is maintained.
 */

package org.readium.r2.shared

import java.io.File
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.readium.r2.shared.extensions.toListTest
import org.readium.r2.shared.extensions.toMapTest
import org.readium.r2.shared.util.resource.Resource

/**
 * Asserts that two [JSONObject] are equal.
 *
 * Numbers are compared by value and not by class: Android's JSON library parses a decimal as a
 * [Double], and the reference implementation used on the JVM as a [BigDecimal].
 */
fun assertJSONEquals(expected: JSONObject, actual: JSONObject) {
    assertEquals(expected.toMapTest().withNumbersByValue(), actual.toMapTest().withNumbersByValue())
}

/**
 * Asserts that two [JSONArray] are equal, numbers by value as in [assertJSONEquals].
 */
fun assertJSONEquals(expected: JSONArray, actual: JSONArray) {
    assertEquals(expected.toListTest().withNumbersByValue(), actual.toListTest().withNumbersByValue())
}

/** Replaces every non-integer number by its [Double] value, all the way down. */
private fun Any?.withNumbersByValue(): Any? = when (this) {
    is Map<*, *> -> entries.associate { it.key to it.value.withNumbersByValue() }
    is List<*> -> map { it.withNumbersByValue() }
    is Number -> when (this) {
        is Int, is Long, is Short, is Byte, is java.math.BigInteger -> this
        else -> toDouble()
    }
    else -> this
}

class Fixtures(val path: String? = null) {

    fun urlAt(resourcePath: String): URL {
        val path = this.path?.let { "$it/$resourcePath" } ?: resourcePath
        return Fixtures::class.java.getResource(path)!!
    }

    fun pathAt(resourcePath: String): String =
        urlAt(resourcePath).path

    fun fileAt(resourcePath: String): File =
        File(pathAt(resourcePath))
}

internal fun Resource.readBlocking(range: LongRange? = null) = runBlocking { read(range) }

internal fun Resource.lengthBlocking() = runBlocking { length() }
