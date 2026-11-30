package com.patchscratch.novelnotifier

/**
 * App-wide logger, split by platform so code shared with the desktop JVM can
 * log. Same name and signatures as the object that lived in :app, so none of
 * its call sites change.
 *
 * Two overloads instead of one function with a default argument: an expect
 * declaration cannot carry default values, and shared code must be able to
 * make the two-argument call exactly like :app always has.
 *
 * Android: logcat mirror plus a rotating file in filesDir (no-op until
 * `DebugLog.init(context)`). Desktop: stdout.
 */
expect object DebugLog {
    /** One line to the log; on Android also into the rotating file. */
    fun log(tag: String, message: String)
    /** The same with what went wrong; the stack trace goes along. */
    fun log(tag: String, message: String, error: Throwable?)
}
