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

/**
 * The only state of a scan across the trip to the camera (app integration 8b):
 * written to outState, so it survives rotation and process death.
 *
 * @param endId the end the photo belongs to, fixed before the camera opens
 * @param originalPath the camera's file; null while the camera is open
 * @param storedImageName set once the 2048 px copy hangs on the end
 * @param candidates non-null while the face choice is open: the discs offered
 *   (face-choice design); the original is kept until the choice is made
 * @param faceHint the face the user tapped, relative to the photo, for the second scan
 */
data class PendingScan(
    val endId: Long,
    val originalPath: String?,
    val storedImageName: String?,
    val candidates: List<FaceCandidate>? = null,
    val faceHint: Vec2? = null
) {
    fun toBundle(): Bundle = Bundle().apply {
        putLong(END_ID, endId)
        putString(ORIGINAL_PATH, originalPath)
        putString(STORED_IMAGE_NAME, storedImageName)
        candidateValues()?.let { putDoubleArray(CANDIDATES, it) }
        faceHint?.let { putDoubleArray(FACE_HINT, doubleArrayOf(it.x, it.y)) }
    }

    /** x, y, radius per candidate; null when no choice is open. */
    fun candidateValues(): DoubleArray? =
        candidates?.flatMap { listOf(it.centre.x, it.centre.y, it.radius) }?.toDoubleArray()

    companion object {
        private const val END_ID = "end_id"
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
            return PendingScan(
                bundle.getLong(END_ID),
                bundle.getString(ORIGINAL_PATH),
                bundle.getString(STORED_IMAGE_NAME),
                candidatesOf(bundle.getDoubleArray(CANDIDATES)),
                hint
            )
        }
    }
}
