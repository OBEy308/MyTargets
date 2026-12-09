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

import android.os.Bundle
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate

/** One photograph of the scan: the camera's file and, once made, the copy hanging on the end. */
data class PendingPhoto(val originalPath: String, val storedImageName: String?)

/**
 * The only state of a scan across the trip to the camera (app integration 8b):
 * written to outState, so it survives rotation and process death.
 *
 * @param endId the end the photographs belong to, fixed before the camera opens
 * @param photos the photographs taken so far, in order
 * @param capturing photographs are being taken: the camera is open or the dialog
 *   "Photo N taken" is up; false from "Auswerten" on
 * @param startedAt when the camera app was opened in its free mode (burst-scan design): the
 *   photographs are collected from the gallery after the return; null in the loop of
 *   one photograph per camera trip
 * @param candidates non-null while the face choice is open: the discs offered
 *   (face-choice design); the originals are kept until the choice is made
 * @param faceHint the face the user tapped, relative to the photograph [hintIndex]
 * @param hintIndex the photograph the face choice is open for, then the one the tap
 *   was made on; null without either
 */
data class PendingScan(
    val endId: Long,
    val photos: List<PendingPhoto>,
    val capturing: Boolean,
    val startedAt: Long? = null,
    val candidates: List<FaceCandidate>? = null,
    val faceHint: Vec2? = null,
    val hintIndex: Int? = null
) {
    val full: Boolean get() = photos.size >= MAX_PHOTOS

    /** A photograph arrived: appended; still capturing until "Auswerten". */
    fun withPhoto(path: String): PendingScan =
        copy(photos = photos + PendingPhoto(path, null))

    /**
     * Only the photographs whose original is still [present]; null if none is left
     * but there were some (a run finished after this state was saved). An open face
     * choice or a hint on a dropped photograph goes with it, the rest is renumbered.
     */
    fun keepingPresent(present: (String) -> Boolean): PendingScan? {
        val kept = photos.filter { present(it.originalPath) }
        if (kept.size == photos.size) return this
        if (kept.isEmpty()) return null
        val hinted = hintIndex?.let { photos.getOrNull(it) }
        val newIndex = hinted?.let { h -> kept.indexOf(h).takeIf { it >= 0 } }
        return if (newIndex == null) {
            copy(photos = kept, candidates = null, faceHint = null, hintIndex = null)
        } else {
            copy(photos = kept, hintIndex = newIndex)
        }
    }

    /** The 2048 px copy of the photograph at [path] hangs on the end. */
    fun withStored(path: String, name: String): PendingScan =
        copy(photos = photos.map { if (it.originalPath == path) it.copy(storedImageName = name) else it })

    fun toBundle(): Bundle = Bundle().apply {
        putLong(END_ID, endId)
        putStringArray(ORIGINAL_PATHS, photos.map { it.originalPath }.toTypedArray())
        putStringArray(STORED_IMAGE_NAMES, photos.map { it.storedImageName ?: "" }.toTypedArray())
        putBoolean(CAPTURING, capturing)
        startedAt?.let { putLong(STARTED_AT, it) }
        candidateValues()?.let { putDoubleArray(CANDIDATES, it) }
        faceHint?.let { putDoubleArray(FACE_HINT, doubleArrayOf(it.x, it.y)) }
        hintIndex?.let { putInt(HINT_INDEX, it) }
    }

    /** x, y, radius per candidate; null when no choice is open. */
    fun candidateValues(): DoubleArray? =
        candidates?.flatMap { listOf(it.centre.x, it.centre.y, it.radius) }?.toDoubleArray()

    companion object {
        const val MAX_PHOTOS = 6

        private const val END_ID = "end_id"
        private const val ORIGINAL_PATHS = "original_paths"
        private const val STORED_IMAGE_NAMES = "stored_image_names"
        private const val CAPTURING = "capturing"
        private const val STARTED_AT = "started_at"
        private const val HINT_INDEX = "hint_index"
        // Single-photo keys of the previous version, still read.
        private const val ORIGINAL_PATH = "original_path"
        private const val STORED_IMAGE_NAME = "stored_image_name"
        private const val CANDIDATES = "face_candidates"
        private const val FACE_HINT = "face_hint"

        fun candidatesOf(values: DoubleArray?): List<FaceCandidate>? {
            if (values == null) return null
            require(values.size % 3 == 0) { "three values per candidate, got ${values.size}" }
            return (values.indices step 3).map { FaceCandidate(Vec2(values[it], values[it + 1]), values[it + 2]) }
        }

        fun fromBundle(bundle: Bundle?): PendingScan? {
            if (bundle == null || !bundle.containsKey(END_ID)) return null
            val hint = bundle.getDoubleArray(FACE_HINT)?.takeIf { it.size == 2 }?.let { Vec2(it[0], it[1]) }
            val paths = bundle.getStringArray(ORIGINAL_PATHS)
            val photos: List<PendingPhoto>
            val capturing: Boolean
            if (paths != null) {
                val names = bundle.getStringArray(STORED_IMAGE_NAMES)
                photos = paths.mapIndexed { i, path -> PendingPhoto(path, names?.getOrNull(i)?.takeIf { it.isNotEmpty() }) }
                capturing = bundle.getBoolean(CAPTURING)
            } else {
                val path = bundle.getString(ORIGINAL_PATH)
                photos = if (path == null) emptyList() else listOf(PendingPhoto(path, bundle.getString(STORED_IMAGE_NAME)))
                // The old state: no photo yet means the camera was open.
                capturing = path == null
            }
            return PendingScan(
                bundle.getLong(END_ID),
                photos,
                capturing,
                if (bundle.containsKey(STARTED_AT)) bundle.getLong(STARTED_AT) else null,
                candidatesOf(bundle.getDoubleArray(CANDIDATES)),
                hint,
                // A hint from the previous version was always on its one photograph.
                if (bundle.containsKey(HINT_INDEX)) bundle.getInt(HINT_INDEX) else if (hint != null) 0 else null
            )
        }
    }
}
