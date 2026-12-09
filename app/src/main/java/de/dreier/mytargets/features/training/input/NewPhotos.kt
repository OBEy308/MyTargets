/*
 * Copyright (C) 2026 MyTargets contributors
 *
 * This file is part of MyTargets.
 *
 * MyTargets is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2
 * as published by the Free Software Foundation.
 *
 * MyTargets is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 */

package de.dreier.mytargets.features.training.input

import java.io.File

/** The photographs may be taken this long before the camera opened (clock rounding, burst-scan design 2). */
const val LEAD_MS = 2000L

/** How often the gallery is asked again while the camera app finishes writing (design 3). */
const val POLL_MS = 500L

/** The number of finished photographs must stay the same this long. */
const val STABLE_MS = 1000L

/** After this, what is finished counts. */
const val MAX_WAIT_MS = 3000L

/**
 * One photograph in the gallery. [id] is the MediaStore row; [pending] while the
 * camera app is still writing it.
 */
data class GalleryPhoto(val id: Long, val takenAt: Long, val displayName: String, val pending: Boolean)

/** The camera photographs in the gallery, read only: a burst scan never changes them. */
interface NewPhotos {
    /** Photographs under DCIM taken in [from, to], also those still being written; any order. */
    suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto>

    /** Copies [photo] to [target]; null if it cannot be read. */
    suspend fun copyTo(photo: GalleryPhoto, target: File): File?
}

/**
 * The copy's file name, and through EndPhotoStore.nameFor the stored end image's:
 * unique per scan (two scans of the same gallery photo, MediaStore ids starting over
 * after a restore) and the same again when a scan collects a second time.
 */
fun scanCopyName(startedAt: Long, id: Long): String = "burst-$startedAt-$id.jpg"

/** What a burst scan evaluates: at most [PendingScan.MAX_PHOTOS], oldest first, out of [taken] finished ones. */
data class ScanPhotos(val photos: List<GalleryPhoto>, val taken: Int)

/** The finished photographs taken from [startedAt] − [LEAD_MS] to [returnedAt]; the last six if there are more. */
fun selectScanPhotos(found: List<GalleryPhoto>, startedAt: Long, returnedAt: Long): ScanPhotos {
    val inWindow = found
        .filter { !it.pending && it.takenAt in (startedAt - LEAD_MS)..returnedAt }
        .sortedBy { it.takenAt }
    return ScanPhotos(inWindow.takeLast(PendingScan.MAX_PHOTOS), inWindow.size)
}

/**
 * Asks the gallery until the camera app has finished: nothing in the window still
 * being written and the count unchanged for [STABLE_MS], at most [MAX_WAIT_MS].
 */
suspend fun awaitScanPhotos(
    source: NewPhotos,
    startedAt: Long,
    returnedAt: Long,
    now: () -> Long,
    sleep: suspend (Long) -> Unit
): ScanPhotos {
    val start = now()
    var lastCount = -1
    var lastChange = start
    while (true) {
        val rows = source.takenBetween(startedAt - LEAD_MS, returnedAt)
        val chosen = selectScanPhotos(rows, startedAt, returnedAt)
        val t = now()
        if (chosen.taken != lastCount) {
            lastCount = chosen.taken
            lastChange = t
        }
        val writing = rows.any { it.pending && it.takenAt in (startedAt - LEAD_MS)..returnedAt }
        if (!writing && chosen.taken > 0 && t - lastChange >= STABLE_MS) return chosen
        if (t - start >= MAX_WAIT_MS) return chosen
        sleep(POLL_MS)
    }
}
