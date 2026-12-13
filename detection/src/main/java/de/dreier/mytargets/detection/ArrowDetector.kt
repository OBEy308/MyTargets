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

package de.dreier.mytargets.detection

import de.dreier.mytargets.detection.geometry.CameraIntrinsics
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate
import de.dreier.mytargets.detection.registration.RingTransition
import de.dreier.mytargets.detection.registration.Roll
import org.opencv.core.Mat

/**
 * One detected arrow, in the coordinates `Shot` stores: spot local, centre at
 * the origin, outermost ring at radius one.
 */
data class DetectedShot(
    val faceIndex: Int,
    val x: Float,
    val y: Float,
    val confidence: Float
)

enum class DetectionFailure {
    /** No target face could be located in the photo. */
    FACE_NOT_FOUND,

    /** A face was found, but its spot count does not match the configured target. */
    FACE_MISMATCH
}

/**
 * Where the face lay in the photograph the detector was given: [imageToTarget]
 * maps its pixels to spot-local target coordinates, [imageWidth] and
 * [imageHeight] are its size, i.e. the decoded image after EXIF rotation and
 * any reduction, not the file on disk. The correction layer (8c) draws the
 * stored photo through it.
 */
class DetectedFace(
    val imageToTarget: Mat3,
    val imageWidth: Int,
    val imageHeight: Int,
    val roll: Roll
)

/**
 * [faceCandidates]: the yellow discs to choose from when the registration
 * could not tell which face is meant (face-choice design); only with
 * FACE_MISMATCH, relative to the photograph.
 */
class DetectionResult(
    val shots: List<DetectedShot>,
    val faceConfidence: Float,
    val reason: SelectionReason?,
    val failure: DetectionFailure?,
    val face: DetectedFace?,
    val faceCandidates: List<FaceCandidate> = emptyList()
) {
    init {
        require((face == null) == (failure != null)) {
            "a result carries its face exactly when the detection did not fail"
        }
        require(faceCandidates.isEmpty() || failure == DetectionFailure.FACE_MISMATCH) {
            "face candidates come only with FACE_MISMATCH"
        }
    }

    companion object {
        fun failed(failure: DetectionFailure, candidates: List<FaceCandidate> = emptyList()) = DetectionResult(
            shots = emptyList(),
            faceConfidence = 0f,
            reason = null,
            failure = failure,
            face = null,
            faceCandidates = candidates
        )
    }
}

/**
 * Everything the detector needs that is not the image itself.
 *
 * Deliberately free of Android types so the contract can be exercised in plain
 * JVM tests. [transitions] are the colour transitions the registration fits
 * rings to (Haupt-Spec, stage 2); the app and the corpus runs build them via
 * DetectionRequests.waFull.
 */
data class DetectionRequest(
    val layout: FaceLayout,
    val zoneRadii: List<Double>,
    val transitions: List<RingTransition>,
    val expectedShots: Int,
    val intrinsics: CameraIntrinsics,
    /** The face the user tapped, relative to the photograph; null for the first scan. */
    val faceHint: Vec2? = null
) {
    init {
        require(zoneRadii.isNotEmpty()) { "at least one zone radius is required" }
        require(zoneRadii.all { it > 0.0 }) { "zone radii must be positive" }
        require(transitions.isNotEmpty()) { "the registration needs colour transitions" }
        require(expectedShots > 0) { "an end has at least one shot" }
    }

    /**
     * How many arrows one spot can hold in this end. The app derives the spot
     * of a shot from `index % faceCount`, so with six shots on three spots the
     * indices 0 and 3 share spot 0. Rounded up: four shots on three spots put
     * two on one of them.
     */
    val maxArrowsPerSpot: Int
        get() = (expectedShots + layout.faceCount - 1) / layout.faceCount
}

/**
 * Finds arrows in a photograph of a target face.
 *
 * The interface is narrow on purpose: it is the seam along which the classical
 * pipeline can later be replaced by a learned detector without touching the
 * app. The image comes as an OpenCV Mat so the contract stays testable on the
 * JVM; the app converts its Bitmap (arrow design, Schnittstelle).
 */
interface ArrowDetector {
    /** @param image the original as 8-bit BGR, already turned by its EXIF orientation */
    fun detect(image: Mat, request: DetectionRequest, debug: DebugSink = DebugSink.NONE): DetectionResult
}
