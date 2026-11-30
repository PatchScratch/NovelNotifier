package com.patchscratch.novelnotifier

/**
 * The key/value store under Prefs.kt — the shape of Android's
 * SharedPreferences, which is exactly what it is on the phone (the
 * "novel_prefs" file, its keys unchanged). The desktop keeps the same keys
 * in one JSON file ([JsonPrefs]), so the two read and write alike.
 *
 * An edit is applied whole: every put and remove of its block lands in the
 * store together, or none does.
 */
interface KeyValueStore {
    fun getString(key: String, def: String?): String?
    fun getStringSet(key: String, def: Set<String>?): Set<String>?
    fun getInt(key: String, def: Int): Int
    fun getLong(key: String, def: Long): Long
    fun getBoolean(key: String, def: Boolean): Boolean
    fun contains(key: String): Boolean

    /** Apply [block]'s puts and removes as one edit. */
    fun edit(block: Edit.() -> Unit)

    interface Edit {
        fun putString(key: String, value: String?)
        fun putStringSet(key: String, values: Set<String>?)
        fun putInt(key: String, value: Int)
        fun putLong(key: String, value: Long)
        fun putBoolean(key: String, value: Boolean)
        fun remove(key: String)
    }
}
