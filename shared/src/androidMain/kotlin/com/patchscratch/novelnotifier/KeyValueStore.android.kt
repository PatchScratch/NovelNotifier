package com.patchscratch.novelnotifier

import android.content.SharedPreferences

/**
 * [KeyValueStore] over the phone's SharedPreferences: the same file, the
 * same keys, the same writes as before the helpers moved to the shared
 * module. Nothing is migrated because nothing moved on disk.
 */
class SharedPrefsStore(private val prefs: SharedPreferences) : KeyValueStore {

    override fun getString(key: String, def: String?): String? = prefs.getString(key, def)
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? = prefs.getStringSet(key, def)
    override fun getInt(key: String, def: Int): Int = prefs.getInt(key, def)
    override fun getLong(key: String, def: Long): Long = prefs.getLong(key, def)
    override fun getBoolean(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)
    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun edit(block: KeyValueStore.Edit.() -> Unit) {
        val editor = prefs.edit()
        Editor(editor).block()
        // apply(), as androidx.core's edit {} does by default: the in-memory
        // copy changes at once and the file is written off the main thread.
        editor.apply()
    }

    // Block bodies: SharedPreferences.Editor's puts return the editor, and
    // an expression body would claim that as the return type.
    private class Editor(private val editor: SharedPreferences.Editor) : KeyValueStore.Edit {
        override fun putString(key: String, value: String?) { editor.putString(key, value) }
        override fun putStringSet(key: String, values: Set<String>?) { editor.putStringSet(key, values) }
        override fun putInt(key: String, value: Int) { editor.putInt(key, value) }
        override fun putLong(key: String, value: Long) { editor.putLong(key, value) }
        override fun putBoolean(key: String, value: Boolean) { editor.putBoolean(key, value) }
        override fun remove(key: String) { editor.remove(key) }
    }
}

/** A SharedPreferences as the shared helpers' store — a wrapper, nothing more. */
val SharedPreferences.store: KeyValueStore get() = SharedPrefsStore(this)
