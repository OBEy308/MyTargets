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

package de.dreier.mytargets.detection.registration

import de.dreier.mytargets.detection.DebugSink
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.geometry.Orientation
import de.dreier.mytargets.detection.geometry.Rectification
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.show
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.Locale

/**
 * Stages 1 and 2 of the Haupt-Spec with the method of register.py: shrink to
 * the working size, classify the colours, find and count the yellow discs,
 * find the rings, rectify from two of them, refine over all, orient, anchor
 * the roll, and map back to pixels of the original.
 */
class OpenCvFaceRegistrar : FaceRegistrar {

    override fun register(
        image: Mat,
        request: RegistrationRequest,
        debug: DebugSink
    ): RegistrationOutcome {
        require(!image.empty()) { "the image is empty" }
        require(image.type() == CvType.CV_8UC3) {
            "the image must be 8-bit BGR, got type ${image.type()}"
        }
        val scale = WorkingScale(image.cols(), image.rows())
        val small = Mat()
        try {
            if (scale.isOriginal) {
                image.copyTo(small)
            } else {
                Imgproc.resize(
                    image, small, Size(scale.width.toDouble(), scale.height.toDouble()),
                    0.0, 0.0, Imgproc.INTER_AREA
                )
            }
            return registerWorkingImage(small, scale, request, debug)
        } finally {
            small.release()
        }
    }

    private fun registerWorkingImage(
        small: Mat,
        scale: WorkingScale,
        request: RegistrationRequest,
        debug: DebugSink
    ): RegistrationOutcome {
        val hsv = HsvPixels.fromBgr(small)
        var classes = ColourClassifier.classify(hsv)
        var discs = YellowDiscs.find(classes, scale.f)

        // Second pass, with thresholds taken from the disc itself.
        discs.counted.maxByOrNull { it.radius }?.let { first ->
            ColourClassifier.discReference(hsv, classes, first.centre, first.radius)?.let { reference ->
                classes = ColourClassifier.classify(hsv, reference)
                discs = YellowDiscs.find(classes, scale.f)
            }
        }
        debug.show(DebugImages.CLASSES) { DebugImages.classes(classes) }
        debug.show(DebugImages.DISCS) { DebugImages.discs(small, discs) }
        val taken = when (val choice = chooseDisc(discs, scale, request)) {
            is DiscChoice.Taken -> choice
            is DiscChoice.Refused -> return choice.outcome
        }
        val disc = taken.disc

        // The colours of the second pass came from the largest disc; a chosen
        // other face gets its own (face-choice design, "Farbbezug nach der Wahl").
        // A hint finds its disc among the measured ones, so the largest counted
        // disc may come back as another object with the same centre.
        val largest = discs.counted.maxByOrNull { it.radius }
        if (largest == null || largest.centre.distanceTo(disc.centre) > 0.5 * largest.radius) {
            ColourClassifier.discReference(hsv, classes, disc.centre, disc.radius)?.let { reference ->
                classes = ColourClassifier.classify(hsv, reference)
            }
        }

        val rings = RingSearch.find(classes, disc, request.transitions, scale.f)
        debug.show(DebugImages.RINGS) { DebugImages.rings(small, rings) }
        val accepted = rings.filter { it.accepted }
        if (accepted.size < 2) {
            return failed(
                DetectionFailure.FACE_NOT_FOUND,
                "${accepted.size} usable rings: " +
                    rings.joinToString { "${radius(it.transition.radius)} ${it.rejection ?: "ok"}" }
            )
        }

        val start = startingHomography(accepted)
        val rectified = start.result ?: return failed(
            DetectionFailure.FACE_NOT_FOUND,
            "no starting homography: " + start.rejections.joinToString("; ")
        )

        val refined = HomographyRefinement.refineDroppingRings(
            rectified.imageToTarget,
            accepted.map { RingPoints(it.transition.radius, it.fit!!.inliers) }
        )
        val oriented = Orientation.orient(refined.homography, rectified.imagedCentre)
            ?: return failed(DetectionFailure.FACE_NOT_FOUND, "the refined homography cannot be oriented")

        // The anchor never fails the registration (spec decision 4): a native
        // OpenCV failure during the measurement falls back to no measurement.
        val measurement = try {
            RollAnchor.measure(small, oriented, debug)
        } catch (e: CvException) {
            null
        }
        val anchored = measurement != null && measurement.isAnchor
        val turned = if (anchored) Mat3.rotation(-measurement!!.radians) * oriented else oriented
        val roll = Roll(anchored, measurement?.degrees, measurement?.strength, measurement?.pixels ?: 0)

        // Back to the original: H_orig = H_small * S; conics follow the point
        // mapping small -> original, which is S^-1.
        val s = scale.smallFromOriginal
        val originalFromSmall = requireNotNull(s.inverse()) { "the working scale is singular" }
        val imageToTarget = normalised(turned * s)
        val imagedCentre = imageToTarget.inverse()?.mapPoint(Vec2(0.0, 0.0))
            ?: return failed(DetectionFailure.FACE_NOT_FOUND, "the face centre maps to infinity")
        val fits = refined.rings.map { ring ->
            val attempt = accepted.first { it.transition.radius == ring.radius }
            RingFit(
                radius = ring.radius,
                conic = attempt.fit!!.conic.transformedBy(originalFromSmall),
                points = ring.points.size,
                radialRms = HomographyRefinement.radialRms(turned, ring)
            )
        }
        return RegistrationOutcome.Registered(imageToTarget, imagedCentre, fits, roll, taken.among)
    }

    private sealed interface DiscChoice {
        class Taken(val disc: Disc, val among: Int) : DiscChoice
        class Refused(val outcome: RegistrationOutcome.Failed) : DiscChoice
    }

    /**
     * The disc to register from: the one a hint reaches among all measured
     * discs; else the only counted one; else, when one face is expected, the
     * one [FaceChoice] takes, or the counted discs as candidates.
     */
    private fun chooseDisc(discs: DiscSearch, scale: WorkingScale, request: RegistrationRequest): DiscChoice {
        val hint = request.faceHint
        if (hint != null) {
            val working = Vec2(hint.x * scale.width, hint.y * scale.height)
            val disc = FaceChoice.byHint(discs.measured, working)
                ?: return DiscChoice.Refused(failed(DetectionFailure.FACE_NOT_FOUND, "the hint reaches no disc"))
            return DiscChoice.Taken(disc, 1)
        }
        val counted = discs.counted
        if (counted.isEmpty()) {
            return DiscChoice.Refused(failed(DetectionFailure.FACE_NOT_FOUND, "no yellow disc with red around it"))
        }
        if (request.layout.faceCount == 1) {
            val merged = YellowDiscs.merge(discs.measured)
            return when (val choice = FaceChoice.choose(counted, scale.width, scale.height, merged)) {
                is FaceChoice.Choice.Chosen -> DiscChoice.Taken(choice.disc, counted.size)
                is FaceChoice.Choice.Open -> DiscChoice.Refused(
                    RegistrationOutcome.Failed(
                        DetectionFailure.FACE_MISMATCH,
                        if (counted.size == 1) {
                            "1 yellow disc and a left-out one as central"
                        } else {
                            "${counted.size} yellow discs, none clearly the most central"
                        },
                        (counted + choice.leftOut).map { candidate(it, scale) }
                    )
                )
            }
        }
        if (counted.size != request.layout.faceCount) {
            return DiscChoice.Refused(
                failed(
                    DetectionFailure.FACE_MISMATCH,
                    "${counted.size} yellow discs, expected ${request.layout.faceCount}"
                )
            )
        }
        return DiscChoice.Taken(counted.maxBy { it.radius }, 1)
    }

    /** Relative to the photograph; the half-pixel offset is negligible at this reach. */
    private fun candidate(disc: Disc, scale: WorkingScale) = FaceCandidate(
        Vec2(disc.centre.x / scale.width, disc.centre.y / scale.height),
        disc.radius / scale.width
    )

    private class Start(val result: Rectification.Result?, val rejections: List<String>)

    /**
     * register.py's starting pair: the two best-supported rings whose radius
     * ratio is at most 0.75; when Rectification rejects a pair, the next.
     * Every rejection is kept for the detail.
     */
    private fun startingHomography(accepted: List<RingAttempt>): Start {
        val order = accepted.sortedByDescending { it.fit!!.inliers.size }
        val rejections = ArrayList<String>()
        for (i in order.indices) {
            for (j in i + 1 until order.size) {
                val (inner, outer) = listOf(order[i], order[j]).sortedBy { it.transition.radius }
                if (inner.transition.radius / outer.transition.radius > MAX_PAIR_RATIO) continue
                val attempt = Rectification.attempt(
                    outer.fit!!.conic, outer.transition.radius,
                    inner.fit!!.conic, inner.transition.radius
                )
                when (attempt) {
                    is Rectification.Attempt.Rectified -> return Start(attempt.result, rejections)
                    is Rectification.Attempt.Rejected -> rejections +=
                        "pair ${radius(inner.transition.radius)}/${radius(outer.transition.radius)}: " +
                        attempt.describe()
                }
            }
        }
        if (rejections.isEmpty()) rejections += "no two rings with a radius ratio of at most $MAX_PAIR_RATIO"
        return Start(null, rejections)
    }

    private fun failed(failure: DetectionFailure, detail: String) =
        RegistrationOutcome.Failed(failure, detail)

    private fun normalised(m: Mat3) = m.scaled(1.0 / m[2, 2])

    private fun radius(r: Double) = String.format(Locale.ROOT, "%.1f", r)

    private companion object {
        const val MAX_PAIR_RATIO = 0.75
    }
}
