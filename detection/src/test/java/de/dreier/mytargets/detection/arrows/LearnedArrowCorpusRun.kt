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

import com.google.common.truth.Truth.assertWithMessage
import de.dreier.mytargets.detection.Candidate
import de.dreier.mytargets.detection.FaceLayout
import de.dreier.mytargets.detection.SpotMapping
import de.dreier.mytargets.detection.corpus.CorpusEntry
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.metrics.ArrowBounds
import de.dreier.mytargets.detection.metrics.ArrowGroups
import de.dreier.mytargets.detection.metrics.ArrowMeasurement
import de.dreier.mytargets.detection.metrics.ArrowPins
import de.dreier.mytargets.detection.metrics.ArrowReport
import de.dreier.mytargets.detection.metrics.ArrowRow
import de.dreier.mytargets.detection.metrics.EntryOutcome
import de.dreier.mytargets.detection.metrics.Metrics
import de.dreier.mytargets.detection.metrics.PhotoDiagnosis
import de.dreier.mytargets.detection.metrics.RegistrationError
import de.dreier.mytargets.detection.metrics.ShotMatching
import de.dreier.mytargets.detection.metrics.StageMillis
import de.dreier.mytargets.detection.metrics.TruthDiagnosis
import de.dreier.mytargets.detection.registration.CorpusPhotos
import de.dreier.mytargets.detection.registration.FaceWarp
import de.dreier.mytargets.detection.registration.OpenCvRule
import de.dreier.mytargets.detection.registration.PngDebugSink
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Finds the arrows with the learned finder in every annotated photograph in
 * scope and writes the report and the stage images (design 3d, Messung und
 * Tests). The model was trained on these photographs: the numbers are an
 * upper bound and a regression guard, the estimate on new photographs is the
 * PoC's cross-validation, both named in the report.
 */
class LearnedArrowCorpusRun {

    @get:Rule
    val openCv = OpenCvRule()

    private lateinit var dirs: ArrowCorpusRuns.Dirs
    private lateinit var modelDir: File
    private lateinit var model: ArrowModel
    private lateinit var detector: LearnedArrowDetector

    @Before
    fun requireCorpusAndModel() {
        dirs = ArrowCorpusRuns.dirs()
        val configured = System.getProperty("detection.model.dir")
        assumeTrue("DETECTION_MODEL_DIR is not configured", configured != null)
        modelDir = File(configured!!)
        assumeTrue("model directory does not exist: $configured", modelDir.isDirectory)
        model = ArrowModel.load(modelDir)
        detector = LearnedArrowDetector(model)
    }

    @Test
    fun findsTheArrowsAndWritesTheReport() {
        val rows = ArrayList<ArrowRow>()
        val truths = ArrayList<TruthDiagnosis>()
        val photos = ArrayList<PhotoDiagnosis>()
        val outcomes = ArrayList<EntryOutcome>()
        val homographies = LinkedHashMap<String, List<Double>>()

        val outOfScope = ArrowCorpusRuns.forEachInScope(dirs, "learned-arrows") { photo ->
            val entry = photo.entry
            val image = photo.image
            val request = ArrowCorpusRuns.requestFor(entry, image.cols(), image.rows())
            val analysis = detector.analyse(image, request, PngDebugSink(photo.folder))
            val measured = measure(entry, analysis, request.layout, image.cols(), image.rows())
            rows += measured.row
            truths += measured.truths
            photos += measured.photo
            outcomes += measured.outcome
            if (analysis is LearnedAnalysis.Analysed) {
                homographies[entry.imageName] = CorpusPhotos.values(analysis.registration.imageToTarget)
                val reference = entry.registration?.imageToTarget
                if (reference != null) {
                    CorpusPhotos.writeRectified(
                        image, analysis.registration.imageToTarget, reference, entry.imageName,
                        File(photo.folder, "4-entzerrt.png")
                    )
                }
                ArrowCorpusRuns.writeTruth(
                    image, analysis.registration.imageToTarget, measured.outcome, File(photo.folder, "7-wahrheit.png")
                )
            }
        }

        val oblique = outcomes.filter { ArrowGroups.of(it.entry) == ArrowGroups.OBLIQUE }
        val measurement = ArrowMeasurement.of(rows.count { it.group == ArrowGroups.OBLIQUE }, Metrics.over(oblique))
        val worstBudget = ShotMatching.DEFAULT_POSITION_TOLERANCE +
            (oblique.flatMap { it.entry.shots }.mapNotNull { it.positionTolerance }.maxOrNull() ?: 0.0)
        val listedInScope = outcomes.flatMap { it.entry.shots }
        val ownTips = listedInScope.count { it.tipPixel != null }
        val report = File(dirs.reportDir, "learned-arrows.md")
        report.writeText(
            ArrowReport.render(
                "Learned finder against the corpus", rows, truths, photos, outcomes, outOfScope, preface(rows.size)
            ) +
                "\n## Truth per view\n\n$ownTips of ${listedInScope.size} listed hits in scope " +
                "carry a clicked tip of their own view (`shots[i].tipPx`) and are matched where this run's " +
                "homography puts that tip; the rest are matched against the truth of the end, carried from " +
                "the steepest view. See docs/design/2026-09-16-roll-in-the-measurement.md.\n" +
                ArrowReport.pinsSection(ArrowBounds.pinsFor(measurement, worstBudget))
        )
        println("Learned arrow report: ${report.absolutePath}")
        // The app's own imageToTarget per registered photograph, for the corpus
        // tools (learn/fuse.py --homographies: several views of an end laid on
        // top of each other the way the app would rectify them).
        File(dirs.reportDir, "learned-homographies.json").writeText(
            homographies.entries.joinToString(",\n", "{\n", "\n}\n") { (name, h) ->
                "  \"$name\": [${h.joinToString(", ")}]"
            }
        )

        // Checked after writing, so a failing run still leaves its report.
        val broken = ArrowBounds.violations(measurement, PINS)
        assertWithMessage("bounds of the oblique photographs (training photographs, upper bound):\n" + broken.joinToString("\n"))
            .that(broken).isEmpty()
    }

    /** The preface of the report: what this number is and is not (design 3d, Guete und Messung sind getrennt). */
    private fun preface(photographs: Int): String {
        val m = model.meta
        val cv = m.crossValidation.entries.joinToString("; ") { "${it.key}: ${it.value}" }
        return "Model `${modelDir.name}` (training `${m.training}`, corpus `${m.corpus}`, ${m.inputSize} px, " +
            "threshold ${m.threshold}, ${m.thresholdFrom}).\n\n" +
            "**The model was trained on these photographs.** Every number below is an upper bound and a " +
            "regression guard for the chain warp, network, peaks; it is no estimate of the quality on new " +
            "photographs. That estimate is the PoC's cross-validation: $cv.\n\n" +
            "Two differences to the PoC's metric: the PoC leaves out frontal views whose truth is inherited " +
            "from a sibling without a clicked tip, this run measures all $photographs annotated photographs " +
            "in scope against the truth of the end; and a peak outside the face counted as a false positive " +
            "in the PoC, while here it takes one of the expected places and never reaches the metrics, so the " +
            "false positive count can be lower than the PoC's.\n\n" +
            "Columns: Candidates are the peaks at or above the threshold, Accepted the ones kept by count and " +
            "placed on a spot. Q, registration Q shift, line offsets, common point, NO_SHAFT and RAN_OUT do not " +
            "apply to this finder. The times are registration / warp (with pre-shrink) / network / peaks."
    }

    private class Measured(
        val row: ArrowRow,
        val truths: List<TruthDiagnosis>,
        val photo: PhotoDiagnosis,
        val outcome: EntryOutcome
    )

    private fun measure(
        entry: CorpusEntry,
        analysis: LearnedAnalysis,
        layout: FaceLayout,
        width: Int,
        height: Int
    ): Measured {
        val group = ArrowGroups.of(entry)
        val millis = with(analysis.timings) { StageMillis(registrationMs, warpMs, networkMs, peaksMs) }
        return when (analysis) {
            is LearnedAnalysis.NotRegistered -> notRegistered(entry, group, analysis, millis)
            is LearnedAnalysis.Analysed -> analysed(entry, group, analysis, layout, width, height, millis)
        }
    }

    private fun notRegistered(
        entry: CorpusEntry,
        group: String,
        analysis: LearnedAnalysis.NotRegistered,
        millis: StageMillis
    ): Measured {
        val row = ArrowRow(
            imageName = entry.imageName, group = group, angleDegrees = entry.capture?.angleDegrees,
            outcome = analysis.registration.failure.name, detail = analysis.registration.detail,
            footPointFromCentre = null, registrationError = null, footPointShift = null,
            largestLineOffset = null, commonPointFromFoot = null,
            listed = entry.shots.size, unresolved = entry.unresolvedArrows,
            candidates = 0, accepted = 0, matched = 0, falsePositives = 0, selection = null,
            largestPositionError = null, noShaft = 0, ranOut = 0, millis = millis
        )
        val truths = entry.shots.indices.map { TruthDiagnosis(entry.imageName, group, it, null, null, null, false) }
        val outcome = EntryOutcome(entry, ShotMatching.match(entry, emptyList()), emptyList())
        return Measured(row, truths, PhotoDiagnosis(entry.imageName, group, null), outcome)
    }

    /**
     * Like the classical run's diagnosis: step 1 pairs the metrics made with
     * accepted finds; step 2 matches the remaining hits against the peaks the
     * finder had but did not accept (dropped by the count, by the spot cap);
     * step 3 counts the rest as false. A peak outside the face is neither. Up
     * to the roll: the registrar anchors it, the sidecar reference assumes up
     * in the image.
     */
    private fun analysed(
        entry: CorpusEntry,
        group: String,
        analysis: LearnedAnalysis.Analysed,
        layout: FaceLayout,
        width: Int,
        height: Int,
        millis: StageMillis
    ): Measured {
        val accepted = analysis.accepted
        val detected = accepted.map { ArrowCorpusRuns.record(it.candidate) }
        // A hit without a tip keeps the carried truth, turned by the roll
        // between the sidecar reference and this run (see ArrowCorpusRun).
        val runValues = CorpusPhotos.values(analysis.registration.imageToTarget)
        val reference = entry.registration?.imageToTarget
        val upToRoll = reference?.let { RegistrationError.betweenUpToRoll(it, runValues, width, height) }
        val entry = entry.truthInView(runValues.toDoubleArray(), rollDegrees = upToRoll?.rollDegrees ?: 0.0)
        val match = ShotMatching.match(entry, detected)
        val outcome = EntryOutcome(entry, match, detected)

        // Step 1.
        val foundAndAccepted = match.pairs.associate { pair -> pair.truthIndex to (accepted[pair.detectedIndex] to true) }

        // Step 2: the peaks on the face the finder did not accept -- kept but over
        // the spot cap, or beyond expectedShots by value -- placed like step 6 would.
        val notAccepted = analysis.onFace.filter { f -> accepted.none { it === f } } +
            analysis.peaks.drop(analysis.kept.size).mapNotNull { peak ->
                val located = SpotMapping.locate(FaceWarp.targetOf(Vec2(peak.u, peak.v), model.meta.inputSize), layout)
                located?.let { LearnedFind(peak, Candidate(it.faceIndex, it.local, peak.value)) }
            }
        val remainingIndices = match.unmatchedTruth
        val remainingEntry = entry.copy(shots = remainingIndices.map { entry.shots[it] })
        val remainingMatch = ShotMatching.match(remainingEntry, notAccepted.map { ArrowCorpusRuns.record(it.candidate) })
        val foundButLost = remainingMatch.pairs.associate { pair ->
            remainingIndices[pair.truthIndex] to (notAccepted[pair.detectedIndex] to false)
        }

        val hits = foundAndAccepted + foundButLost
        val truths = entry.shots.indices.map { t ->
            val hit = hits[t]
            TruthDiagnosis(
                imageName = entry.imageName,
                group = group,
                truthIndex = t,
                rank = hit?.let { (find, _) -> analysis.peaks.indexOfFirst { it === find.peak } + 1 },
                confidence = hit?.first?.peak?.value,
                lineOffset = null,
                accepted = hit?.second ?: false
            )
        }

        // Step 3.
        val falseFinds = match.unmatchedDetected.map { accepted[it] } +
            remainingMatch.unmatchedDetected.map { notAccepted[it] }
        val row = ArrowRow(
            imageName = entry.imageName,
            group = group,
            angleDegrees = entry.capture?.angleDegrees,
            outcome = ArrowRow.REGISTERED,
            detail = null,
            footPointFromCentre = null,
            registrationError = upToRoll?.max,
            footPointShift = null,
            largestLineOffset = null,
            commonPointFromFoot = null,
            listed = entry.shots.size,
            unresolved = entry.unresolvedArrows,
            candidates = analysis.peaks.size,
            accepted = accepted.size,
            matched = match.pairs.size,
            falsePositives = Metrics.over(listOf(outcome)).falsePositives,
            selection = analysis.reason.name,
            largestPositionError = match.pairs.mapNotNull { it.distance }.maxOrNull(),
            noShaft = 0,
            ranOut = 0,
            millis = millis
        )
        return Measured(
            row, truths,
            PhotoDiagnosis(entry.imageName, group, falseFinds.maxOfOrNull { it.peak.value }, 0, falseFinds.size),
            outcome
        )
    }

    private companion object {
        /**
         * Pinned from the report of 2026-09-17, model r4-all-2026-09. The model
         * trained on these photographs: the pins are an upper bound and a
         * regression guard for the chain warp, network, peaks, not the quality
         * on new photographs (that is the PoC's cross-validation, 71.3 % at
         * 1.06 FP/view and 63.3 % at 0.64). When the corpus or the model
         * changes the run fails and says so; set them again against a new report.
         *
         * Set again on 2026-09-21 (corpus ac64539) with the series of 17.9.,
         * which the model has NOT seen: its eight oblique views (16 to 22
         * degrees, 44 hits) are the first held-out photographs in this run.
         * 23 of 44 matched (52.3 %; 23 of 38 on the seven registered views) at
         * two false positives, against 264 of 401 (65.8 %) on the training
         * photographs. The 15 frontal views: 44 of 82 at ten false positives.
         * So the pins below are an upper bound for 70 photographs and a
         * measurement for eight.
         *
         * Re-pinned 2026-09-23 after the roll anchor: 290 matched and 12
         * false positives (before 287 and 13), ring values 177 of 179 (before
         * 180 of 183). The corpus and the model are unchanged. On the 63
         * oblique views with their own tips the finder is as before (231 to
         * 230 matched, 11 false positives either way). The anchor first cost
         * 271 and 30 through the metric alone: 13 oblique views (6.6., 4.8.,
         * 15.8. and ten of 10.9.) carry no tips, and their truth, in the sidecar's frame, lay
         * beside arrows that the turned registration placed correctly. Since
         * `truthInView(..., rollDegrees)` turns that truth by the roll between
         * the sidecar reference and this run, those views come to 57 matched
         * and 1 false positive (before the anchor 52 and 2).
         *
         * Re-pinned 2026-09-25 after the registration learned to accept a
         * shot-out gold (YellowDiscs: holes, shafts and straw no longer count
         * against the disc when no clean one is found). The corpus and the
         * model are unchanged. Four more views register (14.9.
         * stark-schraeg_03, 15.9. leicht-schraeg_20 and _21, 17.9.
         * leicht-schraeg_07), no view is lost: 304 matched (before 290) at 12
         * false positives, ring values 181 of 183.
         *
         * Set again on 2026-09-27 (corpus c8d8bbb) with the series of 27.9.,
         * which the model has NOT seen either: its three oblique views (16 to
         * 23 degrees, 18 hits) give 10 of 18 matched (55.6 %) at one false
         * positive; with its six frontal views 32 of 54 (59.3 %) at two. The
         * group comes to 314 matched at 13 false positives, ring values 189
         * of 191. Upper bound for 70 photographs, measurement for eleven.
         *
         * Set again on 2026-09-30 (corpus 77b200d) with the series of 29.9.,
         * which the model has not seen: 30, 25 and 20 m, evening into the dark,
         * one end with flash. Its ten oblique views give 23 of 58 matched
         * (39.7 %) at one false positive, 23 of 42 on the seven views the
         * registration takes; with its 18 frontal views 67 of 164 (40.9 %) at
         * 14, the two flash views 6 of 12 at 6. The group comes to 337 matched
         * at 14 false positives, ring values 202 of 204. Upper bound for 70
         * photographs, measurement for 21.
         *
         * Set again on 2026-11-24 (corpus 1ee81fe) with the hall series of November, which the
         * model has not seen: its one oblique view (22.11., 15.7 degrees, six
         * hits) is not registered (FACE_NOT_FOUND), so the group stays at 337
         * matched and 14 false positives. On its 89 registered frontal views
         * the finder takes 136 of 372 hits at 219 false positives; see the
         * design document's addendum of 2026-11-24.
         *
         * Set again on 2026-11-26 for the model r6-all-2026-11 (training
         * runs/all-2026-11-26, threshold 0.08), trained on every photograph
         * here including the hall series, so the whole group is an upper bound
         * now; its quality on new photographs is r6's cross-validation (hall
         * 81.5 % at 0.65 FP/view, oblique outdoor 81.7 % at 0.43). The group
         * goes from 337 to 382 matched at 14 false positives either way, ring
         * values 232 of 236; the median error bound rises from 0.0064 to
         * 0.0084. Frontal: 661 of 955 at 50 false positives, the hall 69.4 %.
         *
         * Set again on 2026-12-03 (corpus 67f56e3, the hall series of 1. and
         * 2.12., which r6 never saw): two of its 77 views are leicht-schraeg
         * (17 and 19 degrees), so the group grows to 94 photographs and 536
         * hits, 389 matched at 15 false positives, ring values 239 of 243.
         * Frontal: 995 of 1380 at 71 false positives. The new series on their
         * own, with the app's registration: 1.12. 82 of 100 at 4, 2.12. 204 of
         * 264 at 12.
         *
         * Set again on 2026-12-09 (corpus 4ab3579, the hall series of 8.12.,
         * which r6 never saw): one of its 38 views is leicht-schraeg (17
         * degrees, three hits, all matched), so the group grows to 95
         * photographs and 539 hits, 392 matched at 15 false positives, ring
         * values 242 of 246. Frontal: 1107 of 1505 at 76 false positives. The
         * new series on its own: 115 of 128 at 5 on 38 views.
         *
         * Set again on 2026-12-13 (corpus c2a73b5, the hall series of 11.12.,
         * which r6 never saw, the first burst scans): 25 of its 57 views are
         * leicht- or stark-schraeg (one at 30 degrees), 67 of their 75 hits
         * matched at no false positive, so the group grows to 120 photographs
         * and 614 hits, 459 matched at 15 false positives, ring values 277 of
         * 281. Frontal: 1193 of 1601 at 79 false positives. The new series on
         * its own: 153 of 171 at 3 on 57 views.
         *
         * Set again on 2026-12-15 for the model r7-all-2026-12 (threshold 0.10,
         * trained on every photograph here, corpus 0333d12): 127 photographs,
         * 635 hits, 488 matched at 14 false positives, ring values 300 of 304.
         */
        val PINS = ArrowPins(photographs = 127, listed = 635, matched = 488, falsePositives = 14, correctScores = 300, comparableScores = 304, medianErrorBound = 0.007577, p95ErrorBound = 0.016068)
    }
}
