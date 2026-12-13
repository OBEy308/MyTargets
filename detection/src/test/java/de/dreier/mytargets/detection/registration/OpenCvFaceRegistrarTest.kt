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

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.FaceLayout
import de.dreier.mytargets.detection.geometry.Mat3
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.metrics.RegistrationError
import org.junit.Rule
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class OpenCvFaceRegistrarTest {

    @get:Rule
    val openCv = OpenCvRule()

    private val registrar = OpenCvFaceRegistrar()
    private val request = RegistrationRequest(FaceLayout.singleSpot(), RingTransitions.WA_FULL)

    private fun register(photo: Mat): RegistrationOutcome =
        try {
            registrar.register(photo, request)
        } finally {
            photo.release()
        }

    /** Largest registration error against the exact truth, in spot radii, as the corpus run measures it. */
    private fun maxError(targetToPhoto: Mat3, outcome: RegistrationOutcome, width: Int, height: Int): Double {
        assertWithMessage("outcome of the registration")
            .that(outcome).isInstanceOf(RegistrationOutcome.Registered::class.java)
        val registered = outcome as RegistrationOutcome.Registered
        return RegistrationError.between(
            SyntheticFace.values(targetToPhoto.inverse()!!),
            SyntheticFace.values(registered.imageToTarget),
            width, height
        )!!.max
    }

    private fun errorSeenAt(angleDegrees: Double): Double {
        val view = SyntheticFace.view(angleDegrees, 400.0, Vec2(800.0, 600.0))
        return maxError(view, register(SyntheticFace.photograph(1600, 1200, view)), 1600, 1200)
    }

    @Test
    fun registersAFaceHeadOn() {
        assertThat(errorSeenAt(0.0)).isAtMost(0.005)
    }

    @Test
    fun registersAFaceSeenAt30Degrees() {
        assertThat(errorSeenAt(30.0)).isAtMost(0.005)
    }

    @Test
    fun registersAFaceSeenAt45Degrees() {
        assertThat(errorSeenAt(45.0)).isAtMost(0.005)
    }

    private fun register(photo: Mat, hint: Vec2?): RegistrationOutcome =
        try {
            registrar.register(
                photo, RegistrationRequest(FaceLayout.singleSpot(), RingTransitions.WA_FULL, faceHint = hint)
            )
        } finally {
            photo.release()
        }

    private fun registered(outcome: RegistrationOutcome): RegistrationOutcome.Registered {
        assertWithMessage("outcome of the registration")
            .that(outcome).isInstanceOf(RegistrationOutcome.Registered::class.java)
        return outcome as RegistrationOutcome.Registered
    }

    private fun failure(outcome: RegistrationOutcome): RegistrationOutcome.Failed {
        assertWithMessage("outcome of the registration")
            .that(outcome).isInstanceOf(RegistrationOutcome.Failed::class.java)
        return outcome as RegistrationOutcome.Failed
    }

    private fun twoFaces() = SyntheticFace.faces(1600, 600, listOf(Vec2(500.0, 300.0), Vec2(1100.0, 300.0)), 150.0)

    @Test
    fun threeFacesTakeTheMiddleOne() {
        val outcome = registered(register(SyntheticFace.threeFaces()))

        assertThat(outcome.imagedCentre.distanceTo(Vec2(800.0, 300.0))).isLessThan(5.0)
        assertThat(outcome.chosenAmong).isEqualTo(3)
    }

    @Test
    fun twoFacesEquallyCentralAreOpenWithTwoCandidates() {
        val outcome = failure(register(twoFaces()))

        assertThat(outcome.failure).isEqualTo(DetectionFailure.FACE_MISMATCH)
        assertThat(outcome.candidates).hasSize(2)
        val centres = outcome.candidates.map { it.centre }.sortedBy { it.x }
        assertThat(centres[0].x).isWithin(0.01).of(0.3125)
        assertThat(centres[0].y).isWithin(0.01).of(0.5)
        assertThat(centres[1].x).isWithin(0.01).of(0.6875)
        assertThat(centres[1].y).isWithin(0.01).of(0.5)
    }

    @Test
    fun aHintChoosesEachOfTheTwo() {
        val left = registered(register(twoFaces(), Vec2(0.3125, 0.5)))
        val right = registered(register(twoFaces(), Vec2(0.6875, 0.5)))

        assertThat(left.imagedCentre.distanceTo(Vec2(500.0, 300.0))).isLessThan(5.0)
        assertThat(right.imagedCentre.distanceTo(Vec2(1100.0, 300.0))).isLessThan(5.0)
    }

    @Test
    fun aHintIntoNothingIsFaceNotFound() {
        assertThat(failure(register(twoFaces(), Vec2(0.5, 0.1))).failure)
            .isEqualTo(DetectionFailure.FACE_NOT_FOUND)
    }

    @Test
    fun aHintIsCheckedWithASingleFace() {
        val photo = SyntheticFace.photograph(1600, 1200, SyntheticFace.view(0.0, 400.0, Vec2(800.0, 600.0)))
        assertThat(failure(register(photo, Vec2(0.1, 0.1))).failure)
            .isEqualTo(DetectionFailure.FACE_NOT_FOUND)
    }

    @Test
    fun aCentralFaceTheCountLeftOutIsNeverPassedOver() {
        // Gold radii 20 in the middle and 50 beside it: the middle one is under half
        // the largest and not counted. Without looking at it, the neighbour at 0.38
        // would lead the far face at 0.71 and be taken.
        val photo = SyntheticFace.faces(
            1600, 1200, listOf(Vec2(800.0, 600.0), Vec2(420.0, 600.0), Vec2(1350.0, 150.0)),
            radii = listOf(100.0, 250.0, 250.0)
        )
        val outcome = failure(register(photo))

        assertThat(outcome.failure).isEqualTo(DetectionFailure.FACE_MISMATCH)
        val centres = outcome.candidates.map { it.centre }
        assertThat(centres.any { it.x in 0.49..0.51 && it.y in 0.49..0.51 }).isTrue()
    }

    /**
     * The meant face in the middle with a third of its gold shot out (dark holes
     * over 120 degrees, to 0.7 of the gold radius), so the count leaves it out
     * for the clean gold of the face at the lower right edge (2026-10-06 hall).
     */
    private fun shotOutMiddleAndCleanEdge(): Mat {
        val photo = SyntheticFace.faces(1600, 1200, listOf(Vec2(800.0, 600.0), Vec2(1450.0, 1050.0)), 250.0)
        Imgproc.ellipse(
            photo, Point(800.0, 600.0), Size(35.0, 35.0), 0.0, 0.0, 120.0,
            Scalar(30.0, 30.0, 30.0), Imgproc.FILLED
        )
        return photo
    }

    @Test
    fun aLoneCleanDiscAtTheEdgeIsNotTakenOverAShotOutOneInTheMiddle() {
        val outcome = failure(register(shotOutMiddleAndCleanEdge()))

        assertThat(outcome.failure).isEqualTo(DetectionFailure.FACE_MISMATCH)
        val centres = outcome.candidates.map { it.centre }
        assertThat(centres.any { it.x in 0.49..0.51 && it.y in 0.49..0.51 }).isTrue()
    }

    @Test
    fun aHintTakesTheShotOutFaceInTheMiddle() {
        val hinted = registered(register(shotOutMiddleAndCleanEdge(), Vec2(0.5, 0.5)))
        assertThat(hinted.imagedCentre.distanceTo(Vec2(800.0, 600.0))).isLessThan(5.0)
    }

    @Test
    fun aHintFindsADiscTheCountLeftOut() {
        // Gold radii 60 and 28: 0.47 of the largest, so the count drops the small one.
        fun photo() = SyntheticFace.faces(
            1600, 800, listOf(Vec2(450.0, 400.0), Vec2(1250.0, 400.0)), radii = listOf(300.0, 140.0)
        )
        val alone = registered(register(photo()))
        assertThat(alone.chosenAmong).isEqualTo(1)
        assertThat(alone.imagedCentre.distanceTo(Vec2(450.0, 400.0))).isLessThan(5.0)

        val hinted = registered(register(photo(), Vec2(1250.0 / 1600, 0.5)))
        assertThat(hinted.imagedCentre.distanceTo(Vec2(1250.0, 400.0))).isLessThan(5.0)
    }

    @Test
    fun aPhotographWithoutAFaceIsFaceNotFound() {
        val outcome = register(SyntheticFace.blank(1600, 1200))

        assertThat(outcome).isInstanceOf(RegistrationOutcome.Failed::class.java)
        assertThat((outcome as RegistrationOutcome.Failed).failure)
            .isEqualTo(DetectionFailure.FACE_NOT_FOUND)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anImageThatIsNotEightBitBgrIsAProgrammingError() {
        register(Mat(100, 100, CvType.CV_8UC1))
    }

    @Test
    fun centreAndRingConicsComeBackInPixelsOfTheOriginal() {
        // The original is twice the working size, so anything left in working
        // pixels would be off by a factor of two.
        val view = SyntheticFace.view(0.0, 800.0, Vec2(1600.0, 1200.0))

        val outcome = register(SyntheticFace.photograph(3200, 2400, view))

        assertThat(outcome).isInstanceOf(RegistrationOutcome.Registered::class.java)
        outcome as RegistrationOutcome.Registered
        assertThat(outcome.imagedCentre.distanceTo(Vec2(1600.0, 1200.0))).isLessThan(1.0)
        val ring = outcome.rings.first { it.radius == 0.4 }
        assertThat(RobustConic.sampsonDistance(ring.conic, Vec2(1600.0 + 0.4 * 800.0, 1200.0)))
            .isLessThan(1.0)
    }

    private fun registeredWithPaper(paperDegrees: Double): Pair<Mat3, RegistrationOutcome.Registered> {
        val view = SyntheticFace.view(30.0, 300.0, Vec2(800.0, 600.0))
        val outcome = register(SyntheticFace.photograph(1600, 1200, view, paperDegrees = paperDegrees))
        assertThat(outcome).isInstanceOf(RegistrationOutcome.Registered::class.java)
        return view to (outcome as RegistrationOutcome.Registered)
    }

    @Test
    fun thePaperAnchorsTheRoll() {
        val (view, registered) = registeredWithPaper(20.0)

        assertThat(registered.roll.anchored).isTrue()
        assertThat(registered.roll.correctionDegrees).isWithin(1.0).of(20.0)
        // The paper's frame: the true map turned back by the paper's angle.
        val paperFrame = Mat3.rotation(Math.toRadians(-20.0)) * view.inverse()!!
        val error = RegistrationError.betweenUpToRoll(
            SyntheticFace.values(paperFrame), SyntheticFace.values(registered.imageToTarget), 1600, 1200
        )!!
        assertThat(error.rollDegrees).isWithin(1.0).of(0.0)
        assertThat(error.max).isAtMost(0.005)
    }

    @Test
    fun withoutPaperTheRegistrationIsTheOldOne() {
        val registered = register(
            SyntheticFace.photograph(1600, 1200, SyntheticFace.view(30.0, 400.0, Vec2(800.0, 600.0)))
        ) as RegistrationOutcome.Registered

        assertThat(registered.roll.anchored).isFalse()
        assertThat(registered.roll.correctionDegrees).isEqualTo(0.0)
    }
}
