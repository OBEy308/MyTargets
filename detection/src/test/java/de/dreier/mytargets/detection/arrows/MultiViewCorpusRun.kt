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
import de.dreier.mytargets.detection.corpus.CorpusEntry
import de.dreier.mytargets.detection.corpus.CorpusLoader
import de.dreier.mytargets.detection.metrics.EntryOutcome
import de.dreier.mytargets.detection.metrics.Metrics
import de.dreier.mytargets.detection.metrics.ShotMatching
import de.dreier.mytargets.detection.registration.CorpusPhotos
import de.dreier.mytargets.detection.registration.OpenCvRule
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import java.util.Locale

/**
 * Several photographs of one end against single photographs (multi-photo
 * design, Tests, Korpus (Desktop)). For every end of the corpus with at least
 * two annotated views in scope: each view on its own with [LearnedArrowDetector.analyse],
 * averaged over the views of the end (like `fuse.py`'s "single"), and all
 * views together with [LearnedArrowDetector.analyseViews], whose mean heatmap
 * is matched against the truth of the end (shared by its views, so the first
 * view's). An end with no registered view counts with nothing found.
 *
 * Single views are matched against the carried truth of the end, without
 * `truthInView` and the roll, so the single number can come out slightly
 * lower than [LearnedArrowCorpusRun]'s per-view matching.
 *
 * The model r6 trained on every photograph here except the hall series of
 * 27.11., 1.12. and 2.12.; only those three measure the gain, the rest is a
 * regression guard.
 */
class MultiViewCorpusRun {

    @get:Rule
    val openCv = OpenCvRule()

    private lateinit var dirs: ArrowCorpusRuns.Dirs
    private lateinit var modelDir: File
    private lateinit var detector: LearnedArrowDetector

    @Before
    fun requireCorpusAndModel() {
        dirs = ArrowCorpusRuns.dirs()
        val configured = System.getProperty("detection.model.dir")
        assumeTrue("DETECTION_MODEL_DIR is not configured", configured != null)
        modelDir = File(configured!!)
        assumeTrue("model directory does not exist: $configured", modelDir.isDirectory)
        detector = LearnedArrowDetector(ArrowModel.load(modelDir))
    }

    /** One end: [single] values are means over its views, [mean] the averaged heatmap's. */
    private class EndResult(
        val views: List<CorpusEntry>,
        val listed: Int,
        val matchedSingle: Double,
        val fpSingle: Double,
        val registeredViews: Int,
        val matchedMean: Int,
        val fpMean: Int
    ) {
        val hall: Boolean get() = HALL_SERIES.any { views.first().imageName.startsWith(it) }
    }

    private class Sums(results: List<EndResult>) {
        val ends = results.size
        val views = results.sumOf { it.views.size }

        // The brief's listedSingle is the per-end mean of the listed hits over
        // its views; the views of an end share one truth (CorpusEnds), so it
        // equals listed and one number serves both.
        val listed = results.sumOf { it.listed }
        val matchedSingle = results.sumOf { it.matchedSingle }
        val fpSingle = results.sumOf { it.fpSingle }
        val matchedMean = results.sumOf { it.matchedMean }
        val fpMean = results.sumOf { it.fpMean }
    }

    @Test
    fun averagedViewsFindMoreThanSingleViews() {
        val entries = CorpusLoader.load(dirs.root).entries.filter { entry ->
            entry.outOfScope == null && entry.isAnnotated && entry.shots.all { it.position != null }
        }
        val files = CorpusPhotos.filesByName(dirs.root, entries)
        val results = CorpusEnds.groups(entries).map { end -> measure(end, files) }

        val all = Sums(results)
        val hall = Sums(results.filter { it.hall })
        val report = File(dirs.reportDir, "multi-view.md")
        report.writeText(render(results, all, hall))
        println("Multi-view report: ${report.absolutePath}")

        // Checked after writing, so a failing run still leaves its report.
        assertWithMessage("hall series: averaged heatmaps find more than single views (${percent(hall.matchedMean.toDouble(), hall.listed)} against ${percent(hall.matchedSingle, hall.listed)})")
            .that(hall.matchedMean.toDouble() / hall.listed).isGreaterThan(hall.matchedSingle / hall.listed)
        assertWithMessage("hall series: false positives per end, averaged, at most single + $MAX_EXTRA_FP_PER_END")
            .that(hall.fpMean.toDouble() / hall.ends).isAtMost(hall.fpSingle / hall.ends + MAX_EXTRA_FP_PER_END)

        val broken = violations(all)
        assertWithMessage("pins of the multi-view run:\n" + broken.joinToString("\n")).that(broken).isEmpty()
    }

    private fun measure(end: List<CorpusEntry>, files: Map<String, List<File>>): EndResult {
        fun read(entry: CorpusEntry): Mat {
            val file = CorpusPhotos.imageFileOf(dirs.root, entry.imageName, files[entry.imageName].orEmpty())
            val image = Imgcodecs.imread(file.absolutePath)
            check(!image.empty()) { "${entry.imageName}: cannot be decoded" }
            CorpusPhotos.checkDecodedSize(entry, image)
            return image
        }

        // Each view on its own.
        var matchedSingle = 0
        var fpSingle = 0
        for (entry in end) {
            val image = read(entry)
            try {
                val analysis = detector.analyse(image, ArrowCorpusRuns.requestFor(entry, image.cols(), image.rows()))
                if (analysis is LearnedAnalysis.Analysed) {
                    val outcome = outcomeOf(entry, analysis)
                    matchedSingle += outcome.match.pairs.size
                    fpSingle += Metrics.over(listOf(outcome)).falsePositives
                }
            } finally {
                image.release()
            }
        }

        // The averaged find is judged once, against the first view, with its
        // forgiveness for unresolved arrows; the single views each use their own.
        check(end.all { it.unresolvedArrows == end.first().unresolvedArrows }) {
            "${end.first().imageName}: the views of the end list different unresolvedArrows " +
                end.joinToString { "${it.imageName}=${it.unresolvedArrows}" }
        }

        // All views, heatmaps averaged; each view brings its own intrinsics.
        val inputs = end.map { entry ->
            ViewInput {
                val image = read(entry)
                DecodedView(image, ArrowCorpusRuns.requestFor(entry, image.cols(), image.rows()).intrinsics)
            }
        }
        val template = ArrowCorpusRuns.requestFor(end.first(), 1, 1)
        val multi = detector.analyseViews(inputs, template)
        val analysed = multi.analysed
        val outcome = analysed?.let { outcomeOf(end.first(), it) }

        return EndResult(
            views = end,
            listed = end.first().shots.size,
            matchedSingle = matchedSingle.toDouble() / end.size,
            fpSingle = fpSingle.toDouble() / end.size,
            registeredViews = multi.views.count { it is ViewOutcome.Registered },
            matchedMean = outcome?.match?.pairs?.size ?: 0,
            fpMean = outcome?.let { Metrics.over(listOf(it)).falsePositives } ?: 0
        )
    }

    private fun outcomeOf(entry: CorpusEntry, analysis: LearnedAnalysis.Analysed): EntryOutcome {
        val detected = analysis.accepted.map { ArrowCorpusRuns.record(it.candidate) }
        return EntryOutcome(entry, ShotMatching.match(entry, detected), detected)
    }

    private fun render(results: List<EndResult>, all: Sums, hall: Sums): String = buildString {
        appendLine("# Several photographs per end against the corpus")
        appendLine()
        appendLine("Model `${modelDir.name}`. Every end with at least two annotated views in scope (views grouped by their shared truth).")
        appendLine("Single: each view analysed on its own, found and false positives averaged over the views of the end (`fuse.py`'s \"single\").")
        appendLine("Averaged: the heatmaps of the registered views averaged (`analyseViews`), matched against the end's truth; an end without a registered view counts with nothing found.")
        appendLine("r6 trained on every end here except the hall series ${HALL_SERIES.joinToString()}; only those measure the gain.")
        appendLine()
        appendLine("## Sums")
        appendLine()
        appendLine("| Ends | Views | Arrows | Single found | Single FP/end | Averaged found | Averaged FP/end |")
        appendLine("|---|---|---|---|---|---|---|")
        appendLine(sumRow("All ends", all))
        appendLine(sumRow("Hall series", hall))
        appendLine("| `fuse.py`, hall series (app homographies, 2026-12-03) | 44 ends / 89 views / 214 arrows | | 77.3 % | 0.94 | 82.7 % | 0.55 |")
        appendLine()
        appendLine("Pins: ends ${all.ends}, views ${all.views}, listed ${all.listed}, matchedSingle ${two(all.matchedSingle)}, fpSingle ${two(all.fpSingle)}, matchedMean ${all.matchedMean}, fpMean ${all.fpMean}.")
        appendLine()
        appendLine("## Ends")
        appendLine()
        appendLine("| End | Views | Registered | Listed | Single found | Single FP | Averaged found | Averaged FP |")
        appendLine("|---|---|---|---|---|---|---|---|")
        for (r in results) {
            appendLine(
                "| ${r.views.first().imageName.substringBeforeLast('.')} | ${r.views.size} | ${r.registeredViews} | ${r.listed} | " +
                    "${two(r.matchedSingle)} | ${two(r.fpSingle)} | ${r.matchedMean} | ${r.fpMean} |"
            )
        }
    }

    private fun sumRow(name: String, s: Sums): String =
        "| $name | ${s.ends} / ${s.views} / ${s.listed} | | " +
            "${two(s.matchedSingle)} (${percent(s.matchedSingle, s.listed)}) | ${two(s.fpSingle / s.ends)} | " +
            "${s.matchedMean} (${percent(s.matchedMean.toDouble(), s.listed)}) | ${two(s.fpMean.toDouble() / s.ends)} |"

    private fun two(d: Double) = String.format(Locale.ROOT, "%.2f", d)

    private fun percent(count: Double, total: Int) = String.format(Locale.ROOT, "%.1f %%", 100.0 * count / total)

    /** Like [de.dreier.mytargets.detection.metrics.ArrowBounds]: the size exactly, the counts within one. */
    private fun violations(s: Sums): List<String> {
        if (s.ends != PINS.ends || s.views != PINS.views || s.listed != PINS.listed) {
            return listOf(
                "${s.ends} ends, ${s.views} views, ${s.listed} listed hits; pinned at ${PINS.ends}, ${PINS.views}, " +
                    "${PINS.listed}: the corpus changed, so set the pins again against a new report"
            )
        }
        val broken = ArrayList<String>()
        if (s.matchedSingle < PINS.matchedSingle - 1) broken += "single found: ${two(s.matchedSingle)}, at least ${two(PINS.matchedSingle - 1)}"
        if (s.fpSingle > PINS.fpSingle + 1) broken += "single false positives: ${two(s.fpSingle)}, at most ${two(PINS.fpSingle + 1)}"
        if (s.matchedMean < PINS.matchedMean - 1) broken += "averaged found: ${s.matchedMean}, at least ${PINS.matchedMean - 1}"
        if (s.fpMean > PINS.fpMean + 1) broken += "averaged false positives: ${s.fpMean}, at most ${PINS.fpMean + 1}"
        return broken
    }

    /** Over all ends; single values are sums of per-end means. */
    private data class MultiPins(
        val ends: Int,
        val views: Int,
        val listed: Int,
        val matchedSingle: Double,
        val fpSingle: Double,
        val matchedMean: Int,
        val fpMean: Int
    )

    private companion object {
        val HALL_SERIES = listOf("2026-11-27", "2026-12-01", "2026-12-02", "2026-12-08", "2026-12-11", "2026-12-13")

        /** The design's "at most as many false positives per end", with room for rounding. */
        const val MAX_EXTRA_FP_PER_END = 0.05

        /**
         * Pinned from the report of 2026-12-03 (corpus 67f56e3, model
         * r6-all-2026-11): 139 ends of two to four views, 323 views, 688
         * listed hits. Single views find 502.42 (73.0 %) at 33.58 false
         * positives (0.24 per end), the averaged heatmaps 547 (79.5 %) at 22
         * (0.16 per end).
         *
         * The three hall series r6 never saw, 39 ends / 84 views / 187 hits:
         * single 147.5 (78.9 %) at 0.24 false positives per end, averaged
         * 159 (85.0 %) at 0.13. `fuse.py` on the same series measured 77.3 %
         * at 0.94 and 82.7 % at 0.55, over 44 ends / 89 views / 214 hits:
         * it also counts the five ends with only one view (27.11. g03, g05,
         * g06, g07; 2.12. g22), which this run leaves out, and has no
         * placement and no forgiveness for unresolved arrows.
         *
         * Set again on 2026-12-09 (corpus 4ab3579, the hall series of 8.12.,
         * which r6 never saw, joins HALL_SERIES): 157 ends, 361 views, 748
         * listed hits; single 556.42 (74.4 %) at 35.92 false positives,
         * averaged 603 (80.6 %) at 25. The 8.12. series on its own, 18 ends /
         * 38 views / 60 hits: single 54 (90.0 %) at 0.13 false positives per
         * end, averaged 56 (93.3 %) at 0.17.
         * The four unseen hall series together, 57 ends / 122 views / 247 hits:
         * single 201.5 (81.6 %) at 0.20 per end, averaged 215 (87.0 %) at 0.14.
         *
         * Set again on 2026-12-13 (corpus c2a73b5, the hall series of 11.12.,
         * which r6 never saw, joins HALL_SERIES): 177 ends, 418 views, 808
         * listed hits; single 609.58 (75.4 %) at 37.75 false positives,
         * averaged 658 (81.4 %) at 27. The 11.12. series on its own, 20 ends /
         * 57 views / 60 hits: single 53.18 (88.6 %) at 0.09 false positives per
         * end, averaged 55 (91.7 %) at 0.10, as the app's burst scan found.
         * The five unseen hall series together, 77 ends / 179 views / 307 hits:
         * single 254.67 (83.0 %) at 0.18 per end, averaged 270 (87.9 %) at 0.13.
         *
         * Set again on 2026-12-15 for r7-all-2026-12 at 0.10 (corpus 0333d12, 13.12.
         * joins HALL_SERIES; r7 was trained on every series here, so the hall
         * series are no longer unseen): 192 ends, 465 views, 853 hits; single
         * 717.75 at 21.00 FP, averaged 759 at 13 FP.
         */
        val PINS = MultiPins(ends = 192, views = 465, listed = 853, matchedSingle = 717.75, fpSingle = 21.00, matchedMean = 759, fpMean = 13)
    }
}
