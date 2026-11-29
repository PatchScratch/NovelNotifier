package com.patchscratch.novelnotifier.spike

import java.io.File

/**
 * Memory of this process and its children, from `/proc`. `smem` is not installed on this
 * machine, so the numbers are read the way smem would: Pss from `smaps_rollup`, summed over
 * the process tree. Chromium runs its renderer, GPU and utility processes as children of this
 * JVM, so the tree is where the browser's memory shows.
 */
object Memory {
    data class Sample(val selfPssMb: Double, val treePssMb: Double, val processes: Int) {
        override fun toString() = "JVM %.0f MB, with Chromium's processes %.0f MB in %d processes".format(selfPssMb, treePssMb, processes)
    }

    fun sample(): Sample {
        val me = ProcessHandle.current()
        val tree = listOf(me) + me.descendants().toList()
        return Sample(
            selfPssMb = pssKb(me.pid()) / 1024.0,
            treePssMb = tree.sumOf { pssKb(it.pid()) } / 1024.0,
            processes = tree.size,
        )
    }

    /** The children's command lines, to show what they are. */
    fun children(): List<String> =
        ProcessHandle.current().descendants().map { p ->
            val cmd = runCatching { File("/proc/${p.pid()}/cmdline").readText() }.getOrDefault("")
                .replace('\u0000', ' ').trim()
            val kind = Regex("--type=([a-z-]+)").find(cmd)?.groupValues?.get(1) ?: "browser"
            "%6d %-9s %5.0f MB  %s".format(p.pid(), kind, pssKb(p.pid()) / 1024.0, cmd.take(70))
        }.sorted().toList()

    private fun pssKb(pid: Long): Long =
        File("/proc/$pid/smaps_rollup").takeIf { it.canRead() }
            ?.useLines { lines -> lines.firstOrNull { it.startsWith("Pss:") } }
            ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
            ?: 0L
}
