package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.Pairing
import com.patchscratch.novelnotifier.TranslationEdits
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * A windowless check of pairing by code, standing where the pairing window
 * does: a listener with a new code, the code printed, and a wait for the
 * phone (the recipe says the rig, typed on its "Type it instead"):
 *
 *   ./gradlew pairCheck --args="<scratch home> [the address the code names] [where the phone's API really is]"
 *
 * Over the rig's cable: `adb reverse tcp:<port> tcp:<port>` once the port
 * is printed, so the phone reaches this computer at 127.0.0.1; then the
 * paired device is written into the scratch home's config (0600) and its
 * token is tried against the phone's API. It never prints a token.
 */
fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.out.println("usage: pairCheck <scratch home> [address in the code] [the phone's API base]")
        exitProcess(2)
    }
    val home = File(args[0]).apply { mkdirs() }
    val address = args.getOrNull(1) ?: PairingListener.defaultRouteAddress() ?: "127.0.0.1"
    val apiBase = args.getOrNull(2)
    val listener = PairingListener("Dev check", APP_VERSION)
    val paired = CountDownLatch(1)
    var got: PairedDevice? = null
    listener.onPaired = { device -> got = device; paired.countDown() }
    listener.onKnock = { System.out.println("  a knock") }
    val offer = listener.start(address, PairingListener.otherAddresses(address))
    System.out.println("CODE ${offer.text}")
    System.out.println("PORT ${offer.port}")

    val ok = paired.await(170L, TimeUnit.SECONDS)
    listener.close()
    if (!ok) {
        System.out.println("FAIL: nothing paired in time")
        exitProcess(1)
    }
    val device = got!!
    System.out.println("PAIRED with ${device.name} (its address as the request came: ${device.host}:${device.port}); token present: ${device.token.length == 43}")
    val base = apiBase ?: device.baseUrl
    val withPaired = runCatching { CompanionApi(base, device.token, device.id).status(timeoutMs = 8_000) }
    System.out.println("the paired token at $base: " + withPaired.fold({ "ok — ${it.device}, pairing capability ${it.pairing}" }, { "FAILED ${it.message}" }))
    val stray = runCatching { CompanionApi(base, randomTokenSafe(), device.id).status(timeoutMs = 8_000) }
    System.out.println("a token nobody was given: " + stray.fold({ "ANSWERED — wrong" }, { "refused (${it.message})" }))
    // The device into the scratch home's config, for whatever check follows.
    val config = File(home, ".novelnotifier-companion.json")
    TranslationEdits.writeTextAtomic(config, CompanionConfig(devices = listOf(device), activeId = device.id).toJson())
    runCatching { Files.setPosixFilePermissions(config.toPath(), PosixFilePermissions.fromString("rw-------")) }
    System.out.println("PASS" + if (withPaired.isSuccess && stray.isFailure) "" else " — but look at the two lines above")
    exitProcess(if (withPaired.isSuccess && stray.isFailure) 0 else 1)
}

/** A token nobody was given, for the refusal check. */
private fun randomTokenSafe(): String = com.patchscratch.novelnotifier.Pairing.randomToken()
