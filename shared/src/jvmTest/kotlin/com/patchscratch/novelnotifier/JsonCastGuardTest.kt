package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the shared module against casts of JSON values.
 *
 * Android's org.json reads a decimal as a Double. The reference library the
 * desktop builds use (org.json:json, every release since 2023-10) reads it
 * as a BigDecimal, and keeps a JSON null as Java null. Neither compiler sees
 * the difference: the Android compile passes, and the cast dies on the
 * desktop at runtime — or, with `as?`, quietly turns into null.
 *
 * The rule (Wayne, 2026-11-29: accept the reference library, with a guard):
 * read a number with optDouble / optInt / optLong, or take the value as a
 * Number and convert it. Never cast a JSON value to a numeric type.
 *
 * Scope: every source set that ends up on Android (commonMain, jvmShared,
 * androidMain). `jvmMain` is desktop-only code and exempt.
 */
class JsonCastGuardTest {

    private val androidBoundSourceSets = listOf("commonMain", "jvmShared", "androidMain")

    private val numeric = "(Double|Float|Int|Long|Short|Byte)"
    private val casts = listOf(
        Regex("""\bas\?\s*$numeric\b"""),
        Regex("""\bas\s+$numeric\b""")
    )

    @Test
    fun androidBoundSourcesDoNotCastAJsonValue() {
        val offenders = androidBoundSourceSets
            .filter { File("src", it).isDirectory }
            .flatMap { File("src", it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
            .flatMap { offendingLines(it) }
        assertTrue(
            "A JSON value cast to a number in code that ships on Android:\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun guardRecognisesACastOfANumber() {
        // Self-check: the guard must actually catch what it exists for.
        assertEquals(1, offendingLines(listOf("""val n = row.get("bytes") as Double""")).size)
        assertEquals(1, offendingLines(listOf("val n = arr.opt(i) as? Long")).size)
        assertEquals(1, offendingLines(listOf("val n = (v as Int) * 2")).size)
        // Reading through opt*, through a Number, or into an array of numbers is the way.
        assertTrue(offendingLines(listOf(
            """val n = row.optDouble("bytes")""",
            """val n = (row.opt("bytes") as? Number)?.toLong()""",
            "val n = v as? Number",
            "val a = v as? IntArray",
            "val s = v as? String",
            "// as Double in a comment is fine"
        )).isEmpty())
    }

    private fun offendingLines(file: File): List<String> = offendingLines(file.readLines(), file.path)

    private fun offendingLines(lines: List<String>, where: String = "<string>"): List<String> =
        lines.withIndex()
            .filterNot { (_, line) -> line.trim().startsWith("//") || line.trim().startsWith("*") }
            .flatMap { (i, line) ->
                casts.filter { it.containsMatchIn(line) }
                    .map { "$where:${i + 1}: ${line.trim()}" }
            }
}
