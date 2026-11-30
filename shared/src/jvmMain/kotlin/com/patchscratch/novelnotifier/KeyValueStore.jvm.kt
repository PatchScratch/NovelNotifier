package com.patchscratch.novelnotifier

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The desktop's [KeyValueStore]: one JSON file holding the phone's keys.
 *
 * Sections are "string", "set", "int", "long" and "boolean", each a map of
 * key to value. A missing or corrupt file starts empty, as a missing
 * SharedPreferences file does. Every edit changes the in-memory copy and
 * then rewrites the file whole-or-nothing (a sibling temp file, then a
 * rename) — so a read-back never sees half an edit, and a crash mid-write
 * leaves the previous file intact.
 *
 * Numbers are read through opt*, never cast: the JVM's org.json parses a
 * decimal as a BigDecimal, where Android's makes a Double.
 */
class JsonPrefs(file: File) : KeyValueStore {

    private val lock = Any()
    private val file: File
    private val strings = LinkedHashMap<String, String>()
    private val sets = LinkedHashMap<String, LinkedHashSet<String>>()
    private val ints = LinkedHashMap<String, Int>()
    private val longs = LinkedHashMap<String, Long>()
    private val booleans = LinkedHashMap<String, Boolean>()

    init {
        this.file = file
        load()
    }

    private fun load() {
        val raw = try {
            file.takeIf { it.exists() }?.readText().orEmpty()
        } catch (e: Exception) {
            DebugLog.log("PREFS", "could not read ${file.name}", e)
            return
        }
        if (raw.isBlank()) return
        try {
            val json = JSONObject(raw)
            json.optJSONObject("string")?.let { section -> section.keys().forEach { strings[it] = section.optString(it) } }
            json.optJSONObject("set")?.let { section ->
                section.keys().forEach { key ->
                    val arr = section.optJSONArray(key) ?: return@forEach
                    val values = LinkedHashSet<String>()
                    for (i in 0 until arr.length()) values.add(arr.optString(i))
                    sets[key] = values
                }
            }
            json.optJSONObject("int")?.let { section -> section.keys().forEach { ints[it] = section.optInt(it) } }
            json.optJSONObject("long")?.let { section -> section.keys().forEach { longs[it] = section.optLong(it) } }
            json.optJSONObject("boolean")?.let { section -> section.keys().forEach { booleans[it] = section.optBoolean(it) } }
        } catch (e: Exception) {
            // A torn file is not a crash: start empty, as the phone does.
            DebugLog.log("PREFS", "${file.name} could not be parsed; starting empty", e)
            strings.clear(); sets.clear(); ints.clear(); longs.clear(); booleans.clear()
        }
    }

    override fun getString(key: String, def: String?): String? = synchronized(lock) { strings[key] ?: def }
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? =
        synchronized(lock) { sets[key]?.let { LinkedHashSet(it) } ?: def }
    override fun getInt(key: String, def: Int): Int = synchronized(lock) { ints[key] ?: def }
    override fun getLong(key: String, def: Long): Long = synchronized(lock) { longs[key] ?: def }
    override fun getBoolean(key: String, def: Boolean): Boolean = synchronized(lock) { booleans[key] ?: def }
    override fun contains(key: String): Boolean = synchronized(lock) {
        strings.containsKey(key) || sets.containsKey(key) || ints.containsKey(key) ||
            longs.containsKey(key) || booleans.containsKey(key)
    }

    override fun edit(block: KeyValueStore.Edit.() -> Unit) {
        val json = synchronized(lock) {
            val editor = Editor()
            editor.block()
            // An edit that changed nothing writes nothing, and leaves the file as it was.
            if (!editor.changed) return
            saveJson()
        }
        // The memory copy already answers reads, as apply() does on the phone.
        try {
            TranslationEdits.writeTextAtomic(file, json.toString())
        } catch (e: Exception) {
            DebugLog.log("PREFS", "could not write ${file.name}", e)
        }
    }

    private fun saveJson(): JSONObject {
        val setsJson = JSONObject()
        sets.forEach { (key, values) ->
            val arr = JSONArray()
            values.forEach { arr.put(it) }
            setsJson.put(key, arr)
        }
        return JSONObject()
            .put("string", section(strings))
            .put("set", setsJson)
            .put("int", section(ints))
            .put("long", section(longs))
            .put("boolean", section(booleans))
    }

    private fun <V> section(map: Map<String, V>): JSONObject = JSONObject().also { json ->
        map.forEach { (key, value) -> json.put(key, value) }
    }

    private inner class Editor : KeyValueStore.Edit {
        var changed = false
            private set

        override fun putString(key: String, value: String?) {
            if (value == null) remove(key) else { strings[key] = value; changed = true }
        }

        override fun putStringSet(key: String, values: Set<String>?) {
            if (values == null) remove(key) else { sets[key] = LinkedHashSet(values); changed = true }
        }

        override fun putInt(key: String, value: Int) { ints[key] = value; changed = true }
        override fun putLong(key: String, value: Long) { longs[key] = value; changed = true }
        override fun putBoolean(key: String, value: Boolean) { booleans[key] = value; changed = true }

        override fun remove(key: String) {
            changed = strings.remove(key) != null || sets.remove(key) != null || ints.remove(key) != null ||
                longs.remove(key) != null || booleans.remove(key) != null || changed
        }
    }
}
