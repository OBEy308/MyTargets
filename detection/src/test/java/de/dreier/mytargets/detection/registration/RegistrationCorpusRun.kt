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
import de.dreier.mytargets.detection.corpus.CorpusEntry
import de.dreier.mytargets.detection.corpus.CorpusLoader
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.metrics.Homography
import de.dreier.mytargets.detection.metrics.RegistrationError
import de.dreier.mytargets.detection.metrics.RegistrationReport
import de.dreier.mytargets.detection.metrics.RegistrationRow
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import java.io.File

/**
 * Registers every photograph of the corpus and writes the report and the stage
 * images (registration design, "Korpuslauf, Bericht und Debug-Bilder"). It
 * measures and judges only the face choice (face-choice design, "Tests"):
 * (a) a face chosen among several counted discs is never another one than the
 * reference's; (b) every photograph left open registers when the reference
 * centre is given as the hint; (c) the open ones are listed in the report;
 * (d) no registration at all lands on another face than the reference's.
 */
class RegistrationCorpusRun {

    @get:Rule
    val openCv = OpenCvRule()

    private lateinit var root: File
    private lateinit var reportDir: File

    private val registrar = OpenCvFaceRegistrar()
    private val request = RegistrationRequest(FaceLayout.singleSpot(), RingTransitions.WA_FULL)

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
    fun registersTheCorpusAndWritesTheReport() {
        val entries = CorpusLoader.load(root).entries
        val files = CorpusPhotos.filesByName(root, entries)
        val imagesDir = File(reportDir, "registration")
        imagesDir.deleteRecursively()
        imagesDir.mkdirs()

        val rows = ArrayList<RegistrationRow>()
        val wrongChoices = ArrayList<String>()
        val chosen = ArrayList<String>()
        val open = ArrayList<String>()
        val hintFailures = ArrayList<String>()
        val wrongFaces = ArrayList<String>()
        for (entry in entries) {
            val file = CorpusPhotos.imageFileOf(root, entry.imageName, files[entry.imageName].orEmpty())
            val image = Imgcodecs.imread(file.absolutePath)
            try {
                check(!image.empty()) { "${entry.imageName}: cannot be decoded" }
                CorpusPhotos.checkDecodedSize(entry, image)
                val folder = File(imagesDir, file.nameWithoutExtension).apply { mkdirs() }
                val outcome = registrar.register(image, request, PngDebugSink(folder))
                val reference = referenceFor(entry)
                if (outcome is RegistrationOutcome.Registered && reference != null) {
                    CorpusPhotos.writeRectified(
                        image, outcome.imageToTarget, reference, entry.imageName, File(folder, "4-entzerrt.png")
                    )
                }
                val row = rowFor(entry, outcome, reference, image.cols(), image.rows())
                rows += row
                val max = row.error?.max
                if (outcome is RegistrationOutcome.Registered && max != null && max >= MAX_FACE_ERROR) {
                    wrongFaces += "${entry.imageName}: error max $max"
                }
                if (outcome is RegistrationOutcome.Registered && outcome.chosenAmong > 1) {
                    chosen += "${entry.imageName} (${outcome.chosenAmong} discs, error max ${max ?: "-"})"
                    if (reference != null && (max == null || max >= MAX_CHOSEN_ERROR)) {
                        wrongChoices += "${entry.imageName}: chosen among ${outcome.chosenAmong}, error max $max"
                    }
                }
                if (outcome is RegistrationOutcome.Failed && outcome.candidates.isNotEmpty()) {
                    open += "${entry.imageName} (${outcome.candidates.size} discs)"
                    if (reference != null) {
                        hintedError(image, reference)?.let { hintFailures += "${entry.imageName}: $it" }
                    }
                }
            } finally {
                image.release()
            }
        }

        val report = File(reportDir, "registration.md")
        report.writeText(
            RegistrationReport.render(rows, "Registration against the corpus") +
                "\n## Face chosen among several discs\n\n${chosen.size} photographs" +
                chosen.joinToString("") { "\n- $it" } +
                "\n\n## Open face choice\n\n${open.size} photographs ask which face is meant" +
                open.joinToString("") { "\n- $it" } + "\n"
        )
        println("Registration report: ${report.absolutePath}")
        println("Face chosen among several discs: ${chosen.size}: $chosen")
        println("Open face choice: ${open.size}: $open")

        // Checked after writing, so a failing run still leaves its report.
        assertWithMessage("a face chosen among several discs must be the reference's")
            .that(wrongChoices).isEmpty()
        assertWithMessage("an open choice must register with the reference centre as the hint")
            .that(hintFailures).isEmpty()
        assertWithMessage("no registration may land on another face than the reference's")
            .that(wrongFaces).isEmpty()
    }

    /**
     * Registers [image] again with the reference's centre as the hint, as a tap
     * would give it. Null when that registers within [MAX_HINTED_ERROR]; else why not.
     */
    private fun hintedError(image: Mat, reference: List<Double>): String? {
        val toTarget = Mat3.of(*reference.toDoubleArray())
        val centre = toTarget.inverse()?.mapPoint(Vec2(0.0, 0.0)) ?: return "the reference centre maps to infinity"
        val hint = Vec2(centre.x / image.cols(), centre.y / image.rows())
        val hinted = RegistrationRequest(request.layout, request.transitions, faceHint = hint)
        return when (val outcome = registrar.register(image, hinted)) {
            is RegistrationOutcome.Failed -> "with the hint ${outcome.failure}: ${outcome.detail}"
            is RegistrationOutcome.Registered -> {
                val max = RegistrationError.betweenUpToRoll(
                    reference, CorpusPhotos.values(outcome.imageToTarget), image.cols(), image.rows()
                )?.max
                if (max != null && max <= MAX_HINTED_ERROR) null else "with the hint error max $max"
            }
        }
    }

    /**
     * The reference in WAFull units. WA6Ring references are stored in WA6Ring
     * units, whose radius 1.0 lies at 0.6 of the full face. The photograph
     * with three faces has the middle one as its reference.
     */
    private fun referenceFor(entry: CorpusEntry): List<Double>? {
        val reference = entry.registration?.imageToTarget ?: return null
        return if (entry.target?.model == WA6RING) {
            Homography.scaleTarget(reference, WA6RING_IN_WAFULL_UNITS)
        } else {
            reference
        }
    }

    private fun rowFor(
        entry: CorpusEntry,
        outcome: RegistrationOutcome,
        reference: List<Double>?,
        width: Int,
        height: Int
    ): RegistrationRow = when (outcome) {
        is RegistrationOutcome.Registered -> RegistrationRow(
            imageName = entry.imageName,
            outOfScope = entry.outOfScope,
            outcome = RegistrationRow.REGISTERED,
            detail = null,
            ringsUsed = outcome.rings.map { it.radius },
            worstRingRms = outcome.rings.maxOfOrNull { it.radialRms },
            // Up to the roll: the registrar anchors it, the sidecar reference assumes up in the image.
            error = reference?.let {
                RegistrationError.betweenUpToRoll(it, CorpusPhotos.values(outcome.imageToTarget), width, height)
            }
        )
        is RegistrationOutcome.Failed -> RegistrationRow(
            entry.imageName, entry.outOfScope, outcome.failure.name, outcome.detail,
            emptyList(), null, null
        )
    }

    private companion object {
        /** Spot radii: far below the distance to any neighbouring face. */
        const val MAX_CHOSEN_ERROR = 0.05
        const val MAX_HINTED_ERROR = 0.02

        /**
         * Far above any registration of the meant face (at most 0.027 on
         * 2026-11-26) and far below one of a neighbour (2.8 to 2.9).
         */
        const val MAX_FACE_ERROR = 0.5
        const val WA6RING = "WA6Ring"
        const val WA6RING_IN_WAFULL_UNITS = 0.6
    }
}
