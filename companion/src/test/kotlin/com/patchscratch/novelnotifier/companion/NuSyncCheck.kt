package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.JsonPrefs
import com.patchscratch.novelnotifier.LocalNuSync
import com.patchscratch.novelnotifier.NuCacheSync
import com.patchscratch.novelnotifier.loadListSnapshot
import com.patchscratch.novelnotifier.seriesIndexAll
import com.patchscratch.novelnotifier.walkIsStale
import java.io.File

/**
 * A windowless check of the Novel Updates data sync against a paired phone
 * — the recipe says the rig — with no browser and so no request to the
 * site at all: the point of the sync is that there is none.
 *
 *   ./gradlew nuSyncCheck --args="<scratch home> <a 0600 config naming the phone, in either shape>"
 *
 * It runs the sync twice against a fresh store under the scratch home and
 * prints what each moved and what the store then holds. It never prints the
 * token and never names a series. Shred the config afterwards.
 */
fun main(args: Array<String>) {
    if (args.size < 2) {
        System.out.println("usage: nuSyncCheck <scratch home> <config file>")
        kotlin.system.exitProcess(2)
    }
    val home = File(args[0], ".novelnotifier-desktop").apply { mkdirs() }
    // The pairing file in either shape: the phone in use.
    val device = CompanionConfig.parse(File(args[1]).readText())?.active
    if (device == null) {
        System.out.println("the config file names no phone")
        kotlin.system.exitProcess(2)
    }
    val api = CompanionApi(device.baseUrl, device.token, device.id)

    val status = api.status(timeoutMs = 8_000)
    System.out.println("phone: ${status.device} · app ${status.appVersion} · nu capability ${status.nu}")
    if (status.nu < 1) {
        System.out.println("NO NU ENDPOINTS on this phone — the app there predates the sync.")
        kotlin.system.exitProcess(1)
    }

    val store = File(args[0], ".novelnotifier-desktop")
    val prefs = JsonPrefs(File(store, "prefs.json"))
    val sync = LocalNuSync(store, prefs)

    /** What this computer holds, before and after a sync. */
    fun holdings(label: String) {
        val lists = loadListSnapshot(store)
        System.out.println("$label: ${seriesIndexAll(store).size} series pages, ${NuCacheSync.coverKeys(store).size} covers, " +
            "${lists.lists.size} lists holding ${lists.novelsByList.values.sumOf { it.size }} rows; " +
            "last walk stale=${walkIsStale(prefs)}")
    }

    holdings("before")
    val first = sync.sync(api, progress = { System.out.println("  $it") })
    System.out.println("first sync: $first")
    holdings("after the first")

    val second = sync.sync(api)
    System.out.println("second sync: $second")

    val ok = first.failed == null && second.failed == null && second.seriesTaken == 0 && second.coversTaken == 0
    System.out.println(if (ok) "PASS: the second sync moved nothing" else "CHECK: the second sync moved something, or a sync failed")
    kotlin.system.exitProcess(if (ok) 0 else 1)
}
