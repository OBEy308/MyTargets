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

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.DetectionRequest
import de.dreier.mytargets.detection.FaceLayout
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate
import de.dreier.mytargets.detection.registration.FaceRegistrar
import de.dreier.mytargets.detection.registration.OpenCvRule
import de.dreier.mytargets.detection.registration.RegistrationOutcome
import de.dreier.mytargets.detection.registration.RingTransitions
import de.dreier.mytargets.detection.registration.SyntheticFace
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.opencv.core.Mat
import java.io.File

/**
 * Several photographs of one end (multi-photo design, decisions 5 to 7): the
 * heatmaps of the registered views are averaged, a view that does not register
 * or cannot be read stays out, and one view gives what analyse() gives.
 */
class LearnedMultiViewTest {

    @get:Rule
    val openCv = OpenCvRule()

    private lateinit var model: ArrowModel

    @Before
    fun requireModel() {
        val configured = System.getProperty("detection.model.dir")
        assumeTrue("DETECTION_MODEL_DIR is not configured", configured != null)
        val dir = File(configured!!)
        assumeTrue("model directory does not exist: $configured", dir.isDirectory)
        model = ArrowModel.load(dir)
    }

    private val camera = SyntheticCamera(30.0, 650.0, Vec2(1000.0, 750.0))
    private val entries = listOf(Vec2(0.3, 0.35), Vec2(0.1, -0.05), Vec2(-0.3, -0.3))
    private val request = DetectionRequest(
        FaceLayout.singleSpot(), WaFullZones.RADII, RingTransitions.WA_FULL, entries.size, camera.intrinsics
    )

    /** Originals the tests made; each view opens its own copy. */
    private val originals = ArrayList<Mat>()

    /** Every copy a view opened, to see that the detector released it. */
    private val opened = ArrayList<Mat>()

    @After
    fun releaseOriginals() {
        originals.forEach { it.release() }
        opened.forEach { it.release() }
    }

    private fun photograph(of: SyntheticCamera = camera): Mat =
        SyntheticArrows.photograph(of, 2000, 1500, entries.map { SyntheticArrow(it) }).also { originals += it }

    private fun blank(): Mat = SyntheticFace.blank(400, 300).also { originals += it }

    private fun view(original: Mat, of: SyntheticCamera = camera, faceHint: Vec2? = null) = ViewInput(faceHint) {
        DecodedView(original.clone().also { opened += it }, of.intrinsics)
    }

    private val unreadable = ViewInput { null }

    private fun detector(registrar: FaceRegistrar? = null) =
        if (registrar == null) LearnedArrowDetector(model) else LearnedArrowDetector(model, registrar = registrar)

    private fun assertSamePeaks(actual: List<Peak>, expected: List<Peak>) {
        assertThat(actual).hasSize(expected.size)
        for ((a, e) in actual.zip(expected)) {
            assertThat(a.u).isWithin(1e-6).of(e.u)
            assertThat(a.v).isWithin(1e-6).of(e.v)
            assertThat(a.value).isWithin(1e-6).of(e.value)
        }
    }

    private fun single(photo: Mat) = detector().analyse(photo, request) as LearnedAnalysis.Analysed

    @Test
    fun oneViewEqualsAnalyse() {
        val photo = photograph()
        val expected = single(photo)

        val analysed = checkNotNull(detector().analyseViews(listOf(view(photo)), request).analysed)

        assertSamePeaks(analysed.peaks, expected.peaks)
        assertThat(analysed.accepted).hasSize(expected.accepted.size)
        for ((a, e) in analysed.accepted.zip(expected.accepted)) {
            assertThat(a.candidate.faceIndex).isEqualTo(e.candidate.faceIndex)
            assertThat(a.candidate.local.x).isWithin(1e-6).of(e.candidate.local.x)
            assertThat(a.candidate.local.y).isWithin(1e-6).of(e.candidate.local.y)
        }
    }

    @Test
    fun twoIdenticalViewsGiveTheSamePeaks() {
        val photo = photograph()
        val expected = single(photo)

        val analysis = detector().analyseViews(listOf(view(photo), view(photo)), request)

        assertThat(analysis.views.map { it is ViewOutcome.Registered }).containsExactly(true, true)
        assertSamePeaks(checkNotNull(analysis.analysed).peaks, expected.peaks)
    }

    @Test
    fun anUnregisteredViewStaysOutOfTheMean() {
        val photo = photograph()
        val expected = single(photo)
        val failing = { SequenceRegistrar(listOf(null, RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "test"))) }
        val views = listOf(view(photo), view(photo))

        val analysis = detector(failing()).analyseViews(views, request)
        val detected = detector(failing()).detectViews(views, request)

        assertThat(analysis.views[0]).isInstanceOf(ViewOutcome.Registered::class.java)
        assertThat(analysis.views[1]).isInstanceOf(ViewOutcome.NotRegistered::class.java)
        assertSamePeaks(checkNotNull(analysis.analysed).peaks, expected.peaks)
        assertThat(detected.viewsUsed).isEqualTo(1)
        assertThat(detected.viewsTaken).isEqualTo(2)
        assertThat(detected.failedView).isNull()
        assertThat(detected.result.failure).isNull()
    }

    @Test
    fun anUnreadableViewStaysOutOfTheMean() {
        val photo = photograph()
        val expected = single(photo)

        val analysis = detector().analyseViews(listOf(view(photo), unreadable), request)

        assertThat(analysis.views[1]).isEqualTo(ViewOutcome.Unreadable)
        assertSamePeaks(checkNotNull(analysis.analysed).peaks, expected.peaks)
    }

    private val twoCandidates = listOf(
        FaceCandidate(Vec2(0.3, 0.5), 0.05), FaceCandidate(Vec2(0.7, 0.5), 0.05)
    )

    @Test
    fun noRegisteredViewGivesTheFirstFailure() {
        val outcomes = {
            SequenceRegistrar(
                listOf(
                    RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "first"),
                    RegistrationOutcome.Failed(DetectionFailure.FACE_MISMATCH, "second", twoCandidates)
                )
            )
        }
        val views = listOf(view(blank()), view(blank()))

        val analysis = detector(outcomes()).analyseViews(views, request)
        val detected = detector(outcomes()).detectViews(views, request)

        assertThat(analysis.analysed).isNull()
        assertThat(detected.result.failure).isEqualTo(DetectionFailure.FACE_MISMATCH)
        assertThat(detected.result.faceCandidates).containsExactlyElementsIn(twoCandidates).inOrder()
        assertThat(detected.failedView).isEqualTo(1)
        assertThat(detected.viewsUsed).isEqualTo(0)
        assertThat(detected.allUnreadable).isFalse()

        val none = detector().detectViews(listOf(unreadable, unreadable), request)
        assertThat(none.allUnreadable).isTrue()
        assertThat(none.result.failure).isEqualTo(DetectionFailure.FACE_NOT_FOUND)
        assertThat(none.failedView).isNull()
        assertThat(none.viewsTaken).isEqualTo(2)
    }

    @Test
    fun afterAFaceTapNoSecondChoiceOpens() {
        val outcomes = SequenceRegistrar(
            listOf(
                RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "hinted"),
                RegistrationOutcome.Failed(DetectionFailure.FACE_MISMATCH, "unhinted", twoCandidates)
            )
        )
        val views = listOf(view(blank(), faceHint = Vec2(0.3, 0.5)), view(blank()))

        val detected = detector(outcomes).detectViews(views, request)

        assertThat(detected.result.failure).isEqualTo(DetectionFailure.FACE_NOT_FOUND)
        assertThat(detected.result.faceCandidates).isEmpty()
        assertThat(detected.failedView).isEqualTo(0)
        assertThat(detected.allUnreadable).isFalse()
    }

    @Test
    fun withoutAMismatchTheFirstFailureCounts() {
        val outcomes = SequenceRegistrar(
            listOf(
                RegistrationOutcome.Failed(DetectionFailure.FACE_MISMATCH, "first, no candidates"),
                RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "second")
            )
        )

        val detected = detector(outcomes).detectViews(listOf(unreadable, view(blank()), view(blank())), request)

        assertThat(detected.result.failure).isEqualTo(DetectionFailure.FACE_MISMATCH)
        assertThat(detected.failedView).isEqualTo(1)
        assertThat(detected.allUnreadable).isFalse()
    }

    @Test
    fun eachViewGetsItsOwnHint() {
        val recording = RecordingRegistrar()

        detector(recording).analyseViews(listOf(view(blank()), view(blank(), faceHint = Vec2(0.3, 0.5))), request)

        assertThat(recording.requests.map { it.faceHint }).containsExactly(null, Vec2(0.3, 0.5)).inOrder()
    }

    @Test
    fun everyImageIsReleased() {
        val photo = photograph()
        val registrar = SequenceRegistrar(listOf(null, RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "test")))

        detector(registrar).analyseViews(listOf(view(photo), view(photo), unreadable, view(photo)), request)

        assertThat(opened).hasSize(3)
        for ((i, image) in opened.withIndex()) {
            assertWithMessage("image of view $i").that(image.empty()).isTrue()
        }
    }

    @Test
    fun facesConfidenceIsTheMinimum() {
        val steep = SyntheticCamera(30.0, 650.0, Vec2(1000.0, 750.0))
        val flat = SyntheticCamera(10.0, 600.0, Vec2(1000.0, 750.0))
        val steepPhoto = photograph(steep)
        val flatPhoto = photograph(flat)
        val steepAlone = detector().detect(steepPhoto, request)
        val flatAlone = detector().detect(flatPhoto, request.copy(intrinsics = flat.intrinsics))
        // The flat view registers a little better; it goes first, so the minimum is not the first view's.
        assertThat(flatAlone.faceConfidence).isGreaterThan(steepAlone.faceConfidence + 1e-4f)

        val detected = detector().detectViews(listOf(view(flatPhoto, flat), view(steepPhoto, steep)), request)

        assertThat(detected.viewsUsed).isEqualTo(2)
        assertThat(detected.result.faceConfidence).isWithin(1e-6f).of(steepAlone.faceConfidence)
        // The face is the first registered view's (decision 6).
        val face = checkNotNull(detected.result.face)
        val flatFace = checkNotNull(flatAlone.face)
        for (r in 0..2) for (c in 0..2) {
            assertThat(face.imageToTarget[r, c]).isWithin(1e-12).of(flatFace.imageToTarget[r, c])
        }
    }
}
