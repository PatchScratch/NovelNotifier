package com.patchscratch.novelnotifier.companion

/**
 * Mirror of the phone's `/api/v1` JSON contract (see app LanApi.kt).
 * Field names must match exactly — these classes parse what the phone
 * serves, nothing else.
 */

data class LibRef(val id: String, val name: String)

/** GET /api/v1/status: the phone, its app, and its libraries. */
data class DeviceStatus(
    val device: String,
    val appVersion: String,
    val apiVersion: Int,
    val port: Int,
    val libraries: List<LibRef>,
    /** Capability flag: 1 once the phone's app serves the Novel Updates data sync. */
    val nu: Int = 0,
    /** Capability flag: 1 once the phone's app can pair by code. */
    val pairing: Int = 0
)

/** A shelf as the library reply carries it. */
data class Shelf(val id: String, val name: String, val hidden: Boolean)

/** One epub of a series; `linked` is a file left where it lives rather than copied in. */
data class Volume(
    val id: String,
    val title: String,
    val author: String,
    val chapters: Int,
    val addedAt: Long,
    val linked: Boolean,
    val pos: Int
)

/** One series row: its auto-grouping key, its cover volume and its volumes in order. */
data class SeriesRow(
    val id: String,
    val name: String,
    val key: String,
    val description: String,
    val coverBookId: String,
    val volumes: List<Volume>
) {
    val firstVolumeId: String get() = volumes.firstOrNull()?.id ?: ""
    val coverRef: String get() = coverBookId.ifBlank { firstVolumeId }
    val volumeCount: Int get() = volumes.size
    val lastAdded: Long get() = volumes.maxOfOrNull { it.addedAt } ?: 0L
}

/** GET /api/v1/library/<id>, parsed whole. */
data class LibraryData(
    val library: LibRef,
    val shelves: List<Shelf>,
    /** seriesId → shelfId (single membership, move-only — the phone's rule). */
    val assignments: Map<String, String>,
    val series: List<SeriesRow>
) {
    /** The shelf a series sits on, or null when it is unshelved. */
    fun shelfOf(seriesId: String): Shelf? =
        assignments[seriesId]?.let { sid -> shelves.firstOrNull { it.id == sid } }

    /** How many series the shelf holds. */
    fun countIn(shelfId: String): Int = assignments.values.count { it == shelfId }

    val unshelvedCount: Int get() = series.count { assignments[it.id] == null }
}
