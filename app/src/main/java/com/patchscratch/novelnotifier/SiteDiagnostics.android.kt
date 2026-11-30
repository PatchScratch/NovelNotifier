package com.patchscratch.novelnotifier

import android.content.Context

/** The phone's probes: HostProbeService, as the Lists window's buttons always ran it. */
class AndroidSiteDiagnostics(private val context: Context) : SiteDiagnostics {
    override val available: Boolean = true

    override val probing: Boolean get() = HostProbeService.probeAlive

    override fun probeLibrary() {
        if (!HostProbeService.probeAlive) HostProbeService.start(context)
    }

    override fun probeDirectory() {
        if (!HostProbeService.probeAlive) HostProbeService.start(context, HostProbeService.MODE_DIRECTORY)
    }
}
