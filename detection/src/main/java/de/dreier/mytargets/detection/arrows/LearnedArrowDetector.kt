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

package de.dreier.mytargets.detection.arrows

import de.dreier.mytargets.detection.ArrowDetector
import de.dreier.mytargets.detection.DebugSink
import de.dreier.mytargets.detection.DetectedFace
import de.dreier.mytargets.detection.DetectedShot
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.DetectionRequest
import de.dreier.mytargets.detection.DetectionResult
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.registration.FaceRegistrar
import de.dreier.mytargets.detection.registration.FaceWarp
import de.dreier.mytargets.detection.registration.OpenCvFaceRegistrar
import de.dreier.mytargets.detection.registration.RegistrationOutcome
import de.dreier.mytargets.detection.registration.RegistrationRequest
import de.dreier.mytargets.detection.show
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net

/**
 * The learned arrow finder (design 3d): register like the classical finder,
 * shrink and rectify onto the model's input square, run the heatmap network
 * through OpenCV DNN, take the local maxima, place them on spots. No shaft
 * search, no CandidateSelection: the corpus number of the app stays the one
 * of the PoC.
 *
 * The network is read once and lives as long as the instance; its native
 * memory is freed by Net's finalizer, so hold one instance per process, not
 * per photograph. Not thread-safe: one detection at a time.
 */
class LearnedArrowDetector(
    model: ArrowModel,
    private val registrar: FaceRegistrar = OpenCvFaceRegistrar(),
    winograd: Boolean = true
) : ArrowDetector {

    // Only the name and the sidecar are kept: a model read from memory holds
    // 29 MB of weights that are dead once the network is built.
    private val source: String = model.source
    private val meta: ArrowModelMeta = model.meta

    private val net: Net = readNet(model)

    init {
        check(!net.empty()) { "$source: OpenCV read an empty network" }
        // Winograd trades roughly 300 MB for a 2.3 times faster pass (app-path findings of 2026-09-17).
        net.enableWinograd(winograd)
    }

    fun analyse(image: Mat, request: DetectionRequest, debug: DebugSink = DebugSink.NONE): LearnedAnalysis {
        val view = heatOf(image, request, debug, keepWarped = true)
        try {
            return when (val outcome = view.registration) {
                is RegistrationOutcome.Failed -> LearnedAnalysis.NotRegistered(outcome, view.timings)
                is RegistrationOutcome.Registered ->
                    select(checkNotNull(view.heat), outcome, request, view.timings, view.warped, debug)
            }
        } finally {
            view.warped?.release()
        }
    }

    override fun detect(image: Mat, request: DetectionRequest, debug: DebugSink): DetectionResult =
        when (val analysis = analyse(image, request, debug)) {
            is LearnedAnalysis.NotRegistered -> DetectionResult.failed(analysis.registration.failure, analysis.registration.candidates)
            is LearnedAnalysis.Analysed -> resultOf(
                analysis, image.cols(), image.rows(), OpenCvArrowDetector.faceConfidence(analysis.registration)
            )
        }

    /**
     * Several photographs of one end (multi-photo design, decisions 5 and 6):
     * each view is opened, registered, rectified and run through the network
     * in turn, its image released before the next one is opened; the heatmaps
     * of the registered views are averaged, and peaks and placement run once
     * on the mean, as [analyse] does on one heatmap. Each view runs with
     * [template], its own intrinsics and its own face hint. Debug images are
     * shown only for a single view.
     */
    fun analyseViews(views: List<ViewInput>, template: DetectionRequest, debug: DebugSink = DebugSink.NONE): MultiViewAnalysis {
        require(views.isNotEmpty()) { "at least one view is required" }
        val single = views.size == 1
        val viewDebug = if (single) debug else DebugSink.NONE
        val outcomes = ArrayList<ViewOutcome>(views.size)
        var first: RegistrationOutcome.Registered? = null
        var sum: FloatArray? = null
        var timings = LearnedTimings(0, 0, 0, 0)
        // Only for a single view: the rectified image the debug images are drawn on.
        var warped: Mat? = null
        try {
            for (input in views) {
                val decoded = input.open()
                if (decoded == null) {
                    outcomes += ViewOutcome.Unreadable
                    continue
                }
                val request = template.copy(intrinsics = decoded.intrinsics, faceHint = input.faceHint)
                val width = decoded.image.cols()
                val height = decoded.image.rows()
                val view = try {
                    heatOf(decoded.image, request, viewDebug, keepWarped = single)
                } finally {
                    decoded.image.release()
                }
                warped = view.warped
                timings += view.timings
                when (val outcome = view.registration) {
                    is RegistrationOutcome.Failed -> outcomes += ViewOutcome.NotRegistered(outcome)
                    is RegistrationOutcome.Registered -> {
                        outcomes += ViewOutcome.Registered(outcome, width, height)
                        if (first == null) first = outcome
                        val values = checkNotNull(view.heat).values
                        val total = sum ?: FloatArray(values.size).also { sum = it }
                        check(total.size == values.size) { "$source: the views gave heatmaps of different sizes" }
                        for (i in values.indices) total[i] += values[i]
                    }
                }
            }
            val registration = first ?: return MultiViewAnalysis(outcomes, null)
            val total = checkNotNull(sum)
            val n = outcomes.count { it is ViewOutcome.Registered }
            for (i in total.indices) total[i] /= n
            val side = meta.outputSize
            val mean = Heatmap(side, side, total)
            return MultiViewAnalysis(outcomes, select(mean, registration, template, timings, warped, debug))
        } finally {
            warped?.release()
        }
    }

    /**
     * [analyseViews] mapped to what the app takes. The face comes from the
     * first registered view, the face confidence is the lowest of the
     * registered views (decision 6). When none registered, the result reports
     * the failure of the first view with a face hint, without candidates
     * (decision 7), else the first FACE_MISMATCH with candidates, else the
     * first failure, else
     * FACE_NOT_FOUND for views none of which could be read.
     */
    fun detectViews(views: List<ViewInput>, template: DetectionRequest, debug: DebugSink = DebugSink.NONE): MultiViewResult {
        val analysis = analyseViews(views, template, debug)
        val analysed = analysis.analysed
        if (analysed == null) {
            val failures = analysis.views.withIndex().mapNotNull { (i, view) ->
                (view as? ViewOutcome.NotRegistered)?.let { i to it.registration }
            }
            // After a face tap only the tapped view's failure counts, without
            // candidates: a second choice must not open (decision 7).
            failures.firstOrNull { (i, _) -> views[i].faceHint != null }?.let { (index, failed) ->
                return MultiViewResult(DetectionResult.failed(failed.failure), 0, views.size, index, false)
            }
            val chosen = failures.firstOrNull { (_, failed) ->
                failed.failure == DetectionFailure.FACE_MISMATCH && failed.candidates.isNotEmpty()
            } ?: failures.firstOrNull()
                ?: return MultiViewResult(DetectionResult.failed(DetectionFailure.FACE_NOT_FOUND), 0, views.size, null, true)
            val (index, failed) = chosen
            return MultiViewResult(DetectionResult.failed(failed.failure, failed.candidates), 0, views.size, index, false)
        }
        val registered = analysis.views.filterIsInstance<ViewOutcome.Registered>()
        val face = registered.first()
        val faceConfidence = registered.minOf { OpenCvArrowDetector.faceConfidence(it.registration) }
        return MultiViewResult(
            resultOf(analysed, face.imageWidth, face.imageHeight, faceConfidence), registered.size, views.size, null, false
        )
    }

    private fun resultOf(analysis: LearnedAnalysis.Analysed, imageWidth: Int, imageHeight: Int, faceConfidence: Double) =
        DetectionResult(
            shots = analysis.accepted.map {
                val c = it.candidate
                DetectedShot(c.faceIndex, c.local.x.toFloat(), c.local.y.toFloat(), c.confidence.toFloat())
            },
            faceConfidence = faceConfidence.toFloat(),
            reason = analysis.reason,
            failure = null,
            face = DetectedFace(analysis.registration.imageToTarget, imageWidth, imageHeight, analysis.registration.roll)
        )

    /**
     * What one photograph gives before the peaks: its registration and, when
     * it registered, its heatmap. [warped] is the rectified input, kept only
     * when asked for; the caller releases it. [timings] has no peaks time.
     */
    private class ViewHeat(
        val registration: RegistrationOutcome,
        val heat: Heatmap?,
        val warped: Mat?,
        val timings: LearnedTimings
    )

    /** Steps 1 to 4 of design 3d for one photograph: register, rectify, forward. */
    private fun heatOf(image: Mat, request: DetectionRequest, debug: DebugSink, keepWarped: Boolean): ViewHeat {
        val started = System.nanoTime()
        val outcome = registrar.register(image, RegistrationRequest(request.layout, request.transitions, request.faceHint), debug)
        val registered = System.nanoTime()
        val registration = when (outcome) {
            is RegistrationOutcome.Failed ->
                return ViewHeat(outcome, null, null, LearnedTimings(millis(started, registered), 0, 0, 0))
            is RegistrationOutcome.Registered -> outcome
        }
        val warped = rectify(image, registration.imageToTarget)
        var kept = false
        try {
            val rectified = System.nanoTime()
            val heat = forward(warped)
            val forwarded = System.nanoTime()
            kept = keepWarped
            return ViewHeat(
                registration, heat, if (keepWarped) warped else null,
                LearnedTimings(millis(started, registered), millis(registered, rectified), millis(rectified, forwarded), 0)
            )
        } finally {
            if (!kept) warped.release()
        }
    }

    /**
     * Steps 5 and 6: peaks on [heat], cut to expectedShots, placed on spots.
     * [timings] are those of the earlier stages; the peaks time is added. The
     * debug images are drawn on [warped] when it is given.
     */
    private fun select(
        heat: Heatmap,
        registration: RegistrationOutcome.Registered,
        request: DetectionRequest,
        timings: LearnedTimings,
        warped: Mat?,
        debug: DebugSink
    ): LearnedAnalysis.Analysed {
        val started = System.nanoTime()
        val peaks = HeatmapPeaks.find(heat, meta.stride, meta.kernel, meta.threshold)
        val kept = peaks.take(request.expectedShots)
        val placement = LearnedSelection.place(
            kept, meta.inputSize, request.layout, request.expectedShots, request.maxArrowsPerSpot
        )
        val placed = System.nanoTime()
        if (warped != null) {
            debug.show(LearnedDebugImages.HEATMAP) { LearnedDebugImages.heatmap(warped, heat, meta.stride) }
            debug.show(LearnedDebugImages.PEAKS) {
                LearnedDebugImages.peaks(warped, peaks, placement.accepted.map { it.peak }, placement.outsideFace)
            }
        }
        return LearnedAnalysis.Analysed(
            registration, peaks, kept, placement.onFace, placement.outsideFace, placement.accepted, placement.reason,
            timings + LearnedTimings(0, 0, 0, millis(started, placed))
        )
    }

    /** Step 2 of the design: shrink like prepare.py, then warp onto the model's input square. */
    private fun rectify(image: Mat, imageToTarget: Mat3): Mat {
        val size = meta.inputSize
        val shrink = PreShrink.of(image.cols(), image.rows(), meta.preShrinkMaxSide)
        if (shrink.isIdentity) return FaceWarp.warp(image, imageToTarget, size)
        val small = shrink.shrink(image)
        try {
            return FaceWarp.warp(small, shrink.imageToTarget(imageToTarget), size)
        } finally {
            small.release()
        }
    }

    /** Steps 3 and 4: RGB in [0, 1] into the graph, channel 0 of the probabilities out. */
    private fun forward(warped: Mat): Heatmap {
        val size = meta.inputSize
        val blob = Dnn.blobFromImage(
            warped, 1.0 / 255.0, Size(size.toDouble(), size.toDouble()), Scalar(0.0, 0.0, 0.0), true, false
        )
        try {
            net.setInput(blob)
            val out = try {
                net.forward()
            } catch (e: CvException) {
                throw IllegalStateException(
                    "$source: the forward pass failed at inputSize $size; the export is fixed to one " +
                        "input size, check model.json against the export: ${e.message}", e
                )
            }
            try {
                val expected = meta.outputSize
                check(
                    out.dims() == 4 && out.size(0) == 1 && out.size(1) >= 1 &&
                        out.size(2) == expected && out.size(3) == expected && out.type() == CvType.CV_32F
                ) {
                    "$source: expected a float output of 1 x C x $expected x $expected (C >= 1) for " +
                        "inputSize $size and stride ${meta.stride}, got ${shapeOf(out)}"
                }
                val height = out.size(2)
                val width = out.size(3)
                // The output is continuous; as one 2D matrix its first height rows are channel 0.
                check(out.isContinuous()) { "$source: the network output is not continuous, cannot read channel 0" }
                val values = FloatArray(width * height)
                val flat = out.reshape(1, out.size(1) * height)
                try {
                    flat.get(0, 0, values)
                } finally {
                    flat.release()
                }
                return Heatmap(width, height, values)
            } finally {
                out.release()
            }
        } finally {
            blob.release()
        }
    }

    private fun shapeOf(m: Mat) = (0 until m.dims()).joinToString(" x ") { m.size(it).toString() } + " of type ${m.type()}"

    private companion object {
        fun millis(from: Long, to: Long) = (to - from) / 1_000_000

        operator fun LearnedTimings.plus(other: LearnedTimings) = LearnedTimings(
            registrationMs + other.registrationMs, warpMs + other.warpMs,
            networkMs + other.networkMs, peaksMs + other.peaksMs
        )

        fun readNet(model: ArrowModel): Net = try {
            when (val weights = model.weights) {
                is ArrowModel.Weights.InFile -> Dnn.readNetFromONNX(weights.file.absolutePath)
                is ArrowModel.Weights.InMemory -> {
                    // A column vector built with create()+put(), not MatOfByte(*bytes): the
                    // vararg spread makes an extra Java-side copy of the ~29 MB weights, and
                    // readNetFromONNX(Mat) only needs the plain byte buffer OpenCV's
                    // vector_uchar converter expects, which a 1-column CV_8UC1 Mat already is.
                    val bytes = MatOfByte().apply {
                        create(weights.bytes.size, 1, CvType.CV_8UC1)
                        put(0, 0, weights.bytes)
                    }
                    try {
                        Dnn.readNetFromONNX(bytes)
                    } finally {
                        bytes.release()
                    }
                }
            }
        } catch (e: CvException) {
            throw IllegalStateException("cannot read ${model.source}: ${e.message}", e)
        }
    }
}
