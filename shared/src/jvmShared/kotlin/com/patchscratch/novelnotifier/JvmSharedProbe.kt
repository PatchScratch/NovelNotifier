package com.patchscratch.novelnotifier

/**
 * Compile probe for the `jvmShared` source set (Batch 1a). It uses a JDK API
 * so the scaffold commit proves the source-set wiring on BOTH targets before
 * any real code moves in. Removed by the first commit that puts a real file
 * here.
 */
internal object JvmSharedProbe {
    fun fileName(path: String): String = java.io.File(path).name
}
