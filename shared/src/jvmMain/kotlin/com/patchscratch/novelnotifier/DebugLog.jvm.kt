package com.patchscratch.novelnotifier

/**
 * Desktop half of the platform-split logger: plain stdout. Deliberately
 * simple — the desktop app may diverge and stay alpha (Wayne, 2026-11-28).
 */
actual object DebugLog {
    actual fun log(tag: String, message: String) = log(tag, message, null)

    actual fun log(tag: String, message: String, error: Throwable?) {
        val suffix = error?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""
        println("[NovelNotifier] [$tag] $message$suffix")
    }
}
