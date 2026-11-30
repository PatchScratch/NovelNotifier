package com.patchscratch.novelnotifier

import androidx.compose.runtime.compositionLocalOf

/**
 * The host probes behind the Lists window's Diagnostics section (Batch 7f):
 * the phone's HostProbeService walks the sites a library links to, and the
 * NU groups directory. A platform without them shows the section without
 * its probe buttons.
 */
interface SiteDiagnostics {
    /** True where there are probes to run. */
    val available: Boolean get() = false

    /** True while a probe is running. */
    val probing: Boolean get() = false

    fun probeLibrary() {}

    fun probeDirectory() {}

    companion object {
        /** No probes behind the section. */
        val NONE: SiteDiagnostics = object : SiteDiagnostics {}
    }
}

val LocalSiteDiagnostics = compositionLocalOf<SiteDiagnostics> { SiteDiagnostics.NONE }
