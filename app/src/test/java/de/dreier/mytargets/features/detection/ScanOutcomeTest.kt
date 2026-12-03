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

package de.dreier.mytargets.features.detection

import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.DetectionResult
import de.dreier.mytargets.detection.arrows.MultiViewResult
import org.junit.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScanOutcomeTest {

    @Test
    fun aFailureShowsItsCaseAndCause() {
        val cause = IllegalStateException("forward pass failed")

        val text = ScanOutcome.ScanFailed(cause).toString()

        assertTrue(text.startsWith("ScanFailed("), text)
        assertTrue("forward pass failed" in text, text)
    }

    @Test
    fun theSameCaseWithTheSameCauseIsEqual() {
        val cause = UnsatisfiedLinkError("no libopencv_java4")

        assertEquals(ScanOutcome.ModelUnavailable(cause), ScanOutcome.ModelUnavailable(cause))
        assertEquals("Unsupported", ScanOutcome.Unsupported.toString())
    }

    @Test
    fun allPhotosUnreadableGivePhotoUnreadable() {
        // What detectViews answers when every open() returned null, e.g. for two empty files.
        val all = MultiViewResult(DetectionResult.failed(DetectionFailure.FACE_NOT_FOUND), 0, 2, null, true)

        val outcome = ScanOutcomes.of(all, "m")

        val unreadable = assertIs<ScanOutcome.PhotoUnreadable>(outcome)
        assertIs<PhotoUnreadableException>(unreadable.cause)
        assertTrue("2" in unreadable.cause.message.orEmpty(), unreadable.cause.message)
    }

    @Test
    fun theViewsAreCarriedIntoDetected() {
        val failed = DetectionResult.failed(DetectionFailure.FACE_MISMATCH)
        val result = MultiViewResult(failed, 0, 3, 1, false)

        assertEquals(
            ScanOutcome.Detected(failed, "m", viewsUsed = 0, viewsTaken = 3, failedView = 1),
            ScanOutcomes.of(result, "m")
        )
    }
}
