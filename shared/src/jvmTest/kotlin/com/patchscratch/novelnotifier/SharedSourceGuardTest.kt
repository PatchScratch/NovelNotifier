package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the shared module against desktop-only JDK APIs.
 *
 * Neither compiler catches these: they resolve against compileSdk 37 (so the
 * Android compile passes) but die at runtime on phones below the API level
 * that added them — `java.net.http` needs API 33, and :app's minSdk is 26.
 *
 * Scope: every source set that ends up on Android (commonMain, jvmShared,
 * androidMain). `jvmMain` is desktop-only code and is exempt.
 */
class SharedSourceGuardTest {

    private val androidBoundSourceSets = listOf("commonMain", "jvmShared", "androidMain")

    private val forbidden = listOf(
        Regex("""\bjava\.awt\."""),
        Regex("""\bjavax\.swing\."""),
        Regex("""\bjavax\.sound\."""),
        Regex("""\bjavafx\."""),
        Regex("""\bjava\.net\.http\."""),
        Regex("""\bjavax\.imageio\."""),
        Regex("""\bsun\.[a-z]"""),
        Regex("""\bjdk\.[a-z]""")
    )

    @Test
    fun androidBoundSourcesDoNotUseDesktopOnlyApis() {
        val offenders = androidBoundSourceSets
            .filter { File("src", it).isDirectory }
            .flatMap { File("src", it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
            .flatMap { offendingLines(it) }
        assertTrue(
            "Desktop-only API in code that ships on Android:\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun guardRecognisesADesktopOnlyImport() {
        // Self-check: the guard must actually catch what it exists for.
        assertEquals(1, offendingLines(listOf("import java.net.http.HttpClient")).size)
        assertEquals(1, offendingLines(listOf("    val d = java.awt.Desktop.getDesktop()")).size)
        assertTrue(offendingLines(listOf("import java.io.File", "// java.awt. in a comment is fine")).isEmpty())
    }

    private fun offendingLines(file: File): List<String> = offendingLines(file.readLines(), file.path)

    private fun offendingLines(lines: List<String>, where: String = "<string>"): List<String> =
        lines.withIndex()
            .filterNot { ( _, line) -> line.trim().startsWith("//") || line.trim().startsWith("*") }
            .flatMap { (i, line) ->
                forbidden.filter { it.containsMatchIn(line) }
                    .map { "$where:${i + 1}: ${line.trim()}" }
            }
}
