package timber.log

import java.util.logging.Level
import java.util.logging.Logger

/**
 * A stand-in for Timber (https://github.com/JakeWharton/timber), the logger
 * Readium calls. Timber is an Android library; this keeps its name and the
 * few signatures Readium uses, so the vendored sources stay untouched.
 *
 * Lines go to java.util.logging under the `readium` logger, unless a
 * different [sink] is installed.
 */
public object Timber {

    /** Receives every line: level, optional throwable, formatted message. */
    @Volatile
    public var sink: (Level, Throwable?, String) -> Unit = { level, thrown, message ->
        logger.log(level, message, thrown)
    }

    private val logger: Logger = Logger.getLogger("readium")

    public fun v(t: Throwable?, message: String?, vararg args: Any?) = log(Level.FINER, t, message, args)
    public fun v(message: String?, vararg args: Any?) = log(Level.FINER, null, message, args)
    public fun d(t: Throwable?, message: String?, vararg args: Any?) = log(Level.FINE, t, message, args)
    public fun d(message: String?, vararg args: Any?) = log(Level.FINE, null, message, args)
    public fun i(t: Throwable?, message: String?, vararg args: Any?) = log(Level.INFO, t, message, args)
    public fun i(message: String?, vararg args: Any?) = log(Level.INFO, null, message, args)
    public fun w(t: Throwable?, message: String?, vararg args: Any?) = log(Level.WARNING, t, message, args)
    public fun w(message: String?, vararg args: Any?) = log(Level.WARNING, null, message, args)
    public fun e(t: Throwable?, message: String?, vararg args: Any?) = log(Level.SEVERE, t, message, args)
    public fun e(message: String?, vararg args: Any?) = log(Level.SEVERE, null, message, args)

    /** Timber's `Timber.e(throwable)`: the throwable alone is the message. */
    public fun e(t: Throwable?) = log(Level.SEVERE, t, null, emptyArray())

    private fun log(level: Level, thrown: Throwable?, message: String?, args: Array<out Any?>) {
        // Same rule as Timber: the message is a format string when there are arguments.
        val text = if (args.isEmpty()) message else String.format(message ?: "", *args)
        sink(level, thrown, text ?: thrown?.toString() ?: "")
    }
}
