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

import com.google.common.truth.Truth.assertWithMessage
import de.dreier.mytargets.detection.FaceLayout
import de.dreier.mytargets.detection.arrows.CorpusEnds
import de.dreier.mytargets.detection.corpus.CorpusEntry
import de.dreier.mytargets.detection.corpus.CorpusLoader
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.geometry.Vec2
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import java.util.Locale
import kotlin.math.atan2

/**
 * The roll anchor against the corpus (roll-anchor design, Messung): do the
 * views of one end agree on the rotation about the centre?
 *
 * Every view with clicked tips maps them through its own registration; the
 * best rotation from the carried truth to that reading is the view's roll.
 * The truth is the same for every view of an end, so the spread of the rolls
 * over an end's anchored views is what the anchor leaves over. Without the
 * anchor it is the relative roll of the 16.9. measurement, 39.7 degrees on
 * the corpus of 2026-09-23 (as the run reports).
 */
class RollAnchorCorpusRun {

    @get:Rule
    val openCv = OpenCvRule()

    private lateinit var root: File
    private lateinit var reportDir: File

    private val registrar = OpenCvFaceRegistrar()
    private val request = RegistrationRequest(FaceLayout.singleSpot(), RingTransitions.WA_FULL)

    private class ViewRoll(
        val name: String,
        val end: String,
        val roll: Roll,
        /** Roll of the view's reading against the carried truth, as registered. */
        val degrees: Double
    ) {
        /** The same without the anchor's correction: "up in the image". */
        val before: Double get() = degrees + roll.correctionDegrees

        /** What an anchor would leave at [threshold]; null when it would not anchor. */
        fun anchoredAt(threshold: Double): Double? {
            val measured = roll.measuredDegrees ?: return null
            val strength = roll.strength ?: return null
            if (roll.pixels < RollAnchor.MIN_PIXELS || strength < threshold) return null
            return before - measured
        }
    }

    @Before
    fun requireCorpus() {
        val configured = System.getProperty("detection.corpus.dir")
        assumeTrue("DETECTION_CORPUS_DIR is not configured", configured != null)
        root = File(configured!!)
        assumeTrue("corpus directory does not exist: $configured", root.isDirectory)
        reportDir = File(
            checkNotNull(System.getProperty("detection.report.dir")) {
                "detection.report.dir is not set; run this through testDevDebugUnitTest"
            }
        )
    }

    @Test
    fun anchorsTheViewsOfAnEndAlike() {
        val entries = CorpusLoader.load(root).entries.filter { entry ->
            entry.outOfScope == null && entry.shots.any { it.tipPixel != null && it.position != null }
        }
        val files = CorpusPhotos.filesByName(root, entries)
        val imagesDir = File(reportDir, "roll").apply { deleteRecursively(); mkdirs() }

        val views = ArrayList<ViewRoll>()
        val unregistered = ArrayList<String>()
        for (entry in entries) {
            val file = CorpusPhotos.imageFileOf(root, entry.imageName, files[entry.imageName].orEmpty())
            val image = Imgcodecs.imread(file.absolutePath)
            try {
                check(!image.empty()) { "${entry.imageName}: cannot be decoded" }
                CorpusPhotos.checkDecodedSize(entry, image)
                val folder = File(imagesDir, file.nameWithoutExtension).apply { mkdirs() }
                val outcome = registrar.register(image, request, PngDebugSink(folder))
                if (outcome !is RegistrationOutcome.Registered) {
                    unregistered += entry.imageName
                    continue
                }
                views += ViewRoll(entry.imageName, CorpusEnds.endKey(entry), outcome.roll, rollOf(entry, outcome.imageToTarget))
            } finally {
                image.release()
            }
        }

        val ends = views.groupBy { it.end }.values.filter { it.size >= 2 }
        fun worstSpread(threshold: Double): Double =
            ends.maxOfOrNull { end -> spread(end.mapNotNull { it.anchoredAt(threshold) }) } ?: 0.0
        val candidates = views.mapNotNull { it.roll.strength }.distinct().sorted()
        val safe = candidates.firstOrNull { worstSpread(it) <= MAX_SPREAD_DEGREES }
        val worst = worstSpread(RollAnchor.MIN_STRENGTH)
        val known = ends.filter { end -> end.any { it.name.substringBeforeLast('.') == KNOWN_NON_RIGID_END } }
        val others = ends - known.toSet()
        val worstOthers = others.maxOfOrNull { end -> spread(end.mapNotNull { it.anchoredAt(RollAnchor.MIN_STRENGTH) }) } ?: 0.0
        val worstKnown = known.maxOfOrNull { end -> spread(end.mapNotNull { it.anchoredAt(RollAnchor.MIN_STRENGTH) }) } ?: 0.0
        val anchored = views.count { it.roll.anchored }

        val report = File(reportDir, "roll.md")
        report.writeText(render(views, ends, unregistered, safe, worst, worstOthers, worstKnown))
        println("Roll report: ${report.absolutePath}")

        assertWithMessage("the known non-rigid end is in the corpus").that(known).hasSize(1)
        assertWithMessage("largest spread of the anchored rolls within an end, except the known end, degrees")
            .that(worstOthers).isAtMost(MAX_SPREAD_DEGREES)
        assertWithMessage("spread of the anchored rolls within the known non-rigid end, degrees")
            .that(worstKnown).isAtMost(KNOWN_NON_RIGID_SPREAD_DEGREES)
        assertWithMessage("views with clicked tips").that(views.size).isEqualTo(PINS.views)
        assertWithMessage("anchored views").that(anchored).isAtLeast(PINS.anchored)
    }

    /** Best rotation, in degrees, from the carried truth to the view's own reading of its tips. */
    private fun rollOf(entry: CorpusEntry, imageToTarget: Mat3): Double {
        var cross = 0.0
        var dot = 0.0
        for (shot in entry.shots) {
            val tip = shot.tipPixel ?: continue
            val p = shot.position ?: continue
            val o = imageToTarget.mapPoint(Vec2(tip.x, tip.y)) ?: continue
            cross += p.x * o.y - p.y * o.x
            dot += p.x * o.x + p.y * o.y
        }
        return Math.toDegrees(atan2(cross, dot))
    }

    private fun spread(degrees: List<Double>): Double {
        if (degrees.size < 2) return 0.0
        val first = degrees.first()
        val relative = degrees.map { wrap(it - first) }
        return relative.max() - relative.min()
    }

    private fun wrap(d: Double): Double {
        var a = d % 360.0
        if (a > 180.0) a -= 360.0
        if (a <= -180.0) a += 360.0
        return a
    }

    private fun number(d: Double?) = d?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "-"

    private fun render(
        views: List<ViewRoll>,
        ends: List<List<ViewRoll>>,
        unregistered: List<String>,
        safe: Double?,
        worst: Double,
        worstOthers: Double,
        worstKnown: Double
    ): String = buildString {
        appendLine("# Roll anchor against the corpus")
        appendLine()
        appendLine("${views.size} views with clicked tips, ${views.count { it.roll.anchored }} anchored at strength ${number(RollAnchor.MIN_STRENGTH)}; ${ends.size} ends with at least two views.")
        appendLine("Largest spread within an end: ${number(worst)} degrees anchored, ${number(ends.maxOfOrNull { e -> spread(e.map { it.before }) })} degrees before.")
        appendLine("Largest spread within an end except the known end ($KNOWN_NON_RIGID_END): ${number(worstOthers)} degrees anchored (at most $MAX_SPREAD_DEGREES); known end: ${number(worstKnown)} degrees anchored (at most $KNOWN_NON_RIGID_SPREAD_DEGREES).")
        appendLine("Lowest strength that keeps every end within $MAX_SPREAD_DEGREES degrees: ${safe?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "none"}.")
        if (unregistered.isNotEmpty()) appendLine("Not registered: ${unregistered.joinToString()}.")
        appendLine()
        appendLine("## Ends")
        appendLine()
        appendLine("| End | Views | Spread before | Spread anchored | Views anchored |")
        appendLine("|---|---|---|---|---|")
        for ((index, end) in ends.withIndex()) {
            val kept = end.mapNotNull { it.anchoredAt(RollAnchor.MIN_STRENGTH) }
            appendLine("| ${index + 1} | ${end.joinToString { it.name.substringBeforeLast('.') }} | ${number(spread(end.map { it.before }))} | ${number(spread(kept))} | ${kept.size} of ${end.size} |")
        }
        appendLine()
        appendLine("## Views")
        appendLine()
        appendLine("| View | Measured | Strength | Pixels | Anchored | Roll before | Roll anchored |")
        appendLine("|---|---|---|---|---|---|---|")
        for (v in views.sortedBy { it.roll.strength ?: 0.0 }) {
            appendLine("| ${v.name} | ${number(v.roll.measuredDegrees)} | ${v.roll.strength?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "-"} | ${v.roll.pixels} | ${if (v.roll.anchored) "yes" else "no"} | ${number(v.before)} | ${number(v.degrees)} |")
        }
    }

    private class RollPins(val views: Int, val anchored: Int)

    private companion object {
        const val MAX_SPREAD_DEGREES = 5.0

        /**
         * The one end held to a looser bound: the end of the 14.9. steep views
         * stark-schraeg_20, _21 and _22. The 14.9. registrations of the steep
         * views are about 7 % off a rigid map (foot-point check of
         * 2026-09-17), and the remaining residuals of 2.5 to 5 degrees on
         * those views fall into two clusters of about +3.5 and -3 degrees
         * rather than around one value. On _20 the straw boss rather than the
         * paper carries the peak, with strength 6.32, so no threshold on the
         * strength separates it.
         */
        const val KNOWN_NON_RIGID_END = "2026-09-14_sonne_stark-schraeg_20"

        /** Measured 5.1 (printed to one decimal) plus 0.1. */
        const val KNOWN_NON_RIGID_SPREAD_DEGREES = 5.2

        /**
         * Pinned from the run of 2026-09-23 (corpus ac64539): 90 views with
         * clicked tips in 34 ends of at least two views, 68 of them anchored
         * at RollAnchor.MIN_STRENGTH 2.0. The largest spread of the roll
         * within an end is 39.7 degrees before the anchor and 5.1 degrees
         * anchored (the known end; every other end within 5 degrees).
         *
         * The first attempt folded both edge directions modulo 90 into one
         * histogram peak and left 10.9 degrees: on steep views the rectified
         * paper is sheared, its two edge families are not at right angles,
         * and the one peak sat between them wherever their weights put it.
         * Measuring the two directions separately and averaging them modulo
         * 90 cancels the shear to first order, and taking the weaker of the
         * two peaks as the strength drops views where one edge family is not
         * visible at all.
         *
         * Set again on 2026-09-25 after the registration learned to accept a
         * shot-out gold: four more views register, 94 views in 36 ends, 72
         * anchored. The spreads are unchanged (5.1 degrees for the known end,
         * 4.6 for every other).
         *
         * Set again on 2026-09-27 (corpus c8d8bbb): the nine views of 27.9.
         * all carry clicked tips and all are anchored, 103 views in 39 ends,
         * 81 anchored; the spreads stay at 5.1 and 4.6 degrees.
         *
         * Set again on 2026-09-30 (corpus 77b200d): the 28 views of 29.9. all
         * carry clicked tips, 126 views in 49 ends, 104 anchored; the spreads
         * stay at 5.1 and 4.6 degrees.
         *
         * Set again on 2026-10-08 (corpus 4aa486d): the 23 hall views of 6.
         * and 7.10. all carry clicked tips and all are anchored, 149 views in
         * 54 ends, 127 anchored; the spreads stay at 5.1 and 4.6 degrees. Four
         * of them, 2026-10-06_halle_frontal_01 to _04, are anchored on the
         * wrong face: the registration takes a clean neighbouring face at the
         * frame edge.
         *
         * Set again on 2026-11-24 (corpus 1ee81fe, the hall series of November, 107 views,
         * all with clicked tips): 238 views in 88 ends, 216 anchored; the
         * spreads stay at 5.1 and 4.6 degrees. 18 of the new views are not
         * registered: on 13 of 11.11. clean faces lie on the floor in frame
         * and the registration reports FACE_MISMATCH instead of choosing.
         *
         * Set again on 2026-11-25 after the registration learned to choose the
         * most central face (face-choice design): 16 more hall views register,
         * each on the face of its clicked truth, 254 views in 96 ends, 232
         * anchored; the spreads stay at 5.1 and 4.6 degrees. Still not
         * registered among views with tips: the three 3-spot views of 29.9. and
         * 2026-09-29_bedeckt_leicht-schraeg_09, which ask the user instead.
         *
         * Set again on 2026-11-26: a lone counted disc no longer wins over a
         * left-out shot-out gold more central than it. The four views
         * 2026-10-06_halle_frontal_01 to _04 had registered the face below the
         * meant one (error 2.8 to 2.9 spot radii) and now ask the user: 250
         * views in 95 ends, 228 anchored; the spreads stay at 5.1 and 4.6 degrees.
         *
         * Set again on 2026-11-30 (corpus 6065cd5, the hall series of 27.11.,
         * 12 views with clicked tips): all register on the meant face and all
         * are anchored, 262 views in 99 ends, 240 anchored; the spreads stay at
         * 5.1 and 4.6 degrees.
         *
         * Set again on 2026-12-03 (corpus 67f56e3, the hall series of 1. and
         * 2.12., 77 views with clicked tips, two to three per end): all register
         * on the meant face, 339 views in 134 ends with at least two views, 317
         * anchored; the spreads stay at 5.1 and 4.6 degrees.
         *
         * Set again on 2026-12-09 (corpus 4ab3579, the hall series of 8.12.,
         * 38 views with clicked tips, two to three per end): all register on the
         * meant face and all are anchored, 377 views in 152 ends with at least
         * two views, 355 anchored; the spreads stay at 5.1 and 4.6 degrees.
         *
         * Set again on 2026-12-13 (corpus c2a73b5, the hall series of 11.12.,
         * 57 views with clicked tips, two to three per end): all register on the
         * meant face, 42 of them are anchored, 434 views in 172 ends with at
         * least two views, 397 anchored; the spreads stay at 5.1 and 4.6
         * degrees. One unanchored view, 2026-12-11_halle_frontal_26, measures
         * 7.7 degrees at strength 1.35 and is turned that far against its end;
         * lowering MIN_STRENGTH below 2.0 to take it would anchor a wrong view
         * of 15.9. (spread 6 to 10 degrees), so the threshold stays.
         *
         * Set again on 2026-12-15 (corpus 0333d12, the series of 13.12.): 480
         * views with clicked tips, 433 anchored; spreads unchanged (4.6, known end 5.1).
         */
        val PINS = RollPins(views = 480, anchored = 433)
    }
}
