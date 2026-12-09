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

package de.dreier.mytargets.features.training.input

import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate
import de.dreier.mytargets.features.detection.ScanMessage
import de.dreier.mytargets.utils.PhotoAccess
import org.junit.Test
import kotlin.test.assertEquals

/** What the scan brings back for a saved state, e.g. after a process death; without Android. */
class EndScanFlowStepsTest {

    private val empty = PendingScan(endId = 7L, photos = emptyList(), capturing = true)

    @Test
    fun aFreeScanWithoutPhotosCollects() {
        assertEquals(ResumeStep.COLLECT_PHOTOS, resumeStep(empty.copy(startedAt = 5L)))
    }

    @Test
    fun aFreeScanWithItsPhotosGoesOnAsBefore() {
        val collected = empty.copy(startedAt = 5L, photos = listOf(PendingPhoto("/a.jpg", null)), capturing = false)
        assertEquals(ResumeStep.EVALUATE, resumeStep(collected))
    }

    @Test
    fun scanModeTable() {
        for (camera in listOf(true, false)) for (access in PhotoAccess.values()) for (declined in listOf(true, false)) {
            val expected = when {
                !camera -> ScanMode.LOOP
                access == PhotoAccess.FULL -> ScanMode.FREE
                access == PhotoAccess.PARTIAL -> ScanMode.LOOP
                declined -> ScanMode.LOOP
                else -> ScanMode.ASK_PHOTOS
            }
            assertEquals(expected, scanMode(camera, access, declined), "camera=$camera access=$access declined=$declined")
        }
    }

    @Test
    fun aGrantedPermissionAfterADeclineCountsAgain() {
        assertEquals(ScanMode.FREE, scanMode(stillCameraAvailable = true, access = PhotoAccess.FULL, declined = true))
    }

    @Test
    fun noPhotographYetWaitsForTheCamera() {
        assertEquals(ResumeStep.WAIT_FOR_CAMERA, resumeStep(empty))
    }

    @Test
    fun photographsWhileCapturingBringBackTheDialog() {
        assertEquals(ResumeStep.CAPTURE_DIALOG, resumeStep(empty.withPhoto("/a.jpg")))
        assertEquals(ResumeStep.CAPTURE_DIALOG, resumeStep(empty.withPhoto("/a.jpg").withPhoto("/b.jpg")))
    }

    @Test
    fun evaluateStartsTheRun() {
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg").copy(capturing = false)
        assertEquals(ResumeStep.EVALUATE, resumeStep(p))
        assertEquals(ResumeStep.EVALUATE, resumeStep(p.copy(faceHint = Vec2(0.5, 0.5), hintIndex = 1)))
    }

    @Test
    fun anOpenChoiceComesBack() {
        val p = empty.withPhoto("/a.jpg").copy(
            capturing = false,
            candidates = listOf(FaceCandidate(Vec2(0.5, 0.5), 0.05)),
            hintIndex = 0
        )
        assertEquals(ResumeStep.CHOOSE_FACE, resumeStep(p))
    }

    @Test
    fun permissionForANewScan() {
        assertEquals(PermissionStep.START_SCAN, afterPermission(null, granted = true))
        assertEquals(PermissionStep.NOTHING, afterPermission(null, granted = false))
        // A scan whose camera never opened is replaced, as from the menu.
        assertEquals(PermissionStep.START_SCAN, afterPermission(empty, granted = true))
        assertEquals(PermissionStep.NOTHING, afterPermission(empty, granted = false))
    }

    @Test
    fun permissionForAnotherPhotoContinuesTheScan() {
        val p = empty.withPhoto("/a.jpg")
        assertEquals(PermissionStep.OPEN_CAMERA, afterPermission(p, granted = true))
        assertEquals(PermissionStep.CAPTURE_DIALOG, afterPermission(p, granted = false))
    }

    @Test
    fun permissionAtSixPhotosOnlyBringsBackTheDialog() {
        var p = empty
        for (i in 1..6) p = p.withPhoto("/$i.jpg")
        assertEquals(PermissionStep.CAPTURE_DIALOG, afterPermission(p, granted = true))
    }

    @Test
    fun permissionDuringARunStartsANewScan() {
        // Not reachable from the UI (the run's dialog is modal); a new scan as before.
        val p = empty.withPhoto("/a.jpg").copy(capturing = false)
        assertEquals(PermissionStep.START_SCAN, afterPermission(p, granted = true))
    }

    @Test
    fun anotherPhotoOnlyBelowSix() {
        var p = empty
        for (i in 1..5) {
            p = p.withPhoto("/$i.jpg")
            assertEquals(true, offersAnotherPhoto(p), "after photo $i")
        }
        assertEquals(false, offersAnotherPhoto(p.withPhoto("/6.jpg")))
    }

    @Test
    fun afterAFaceTapNoSecondChoiceOpens() {
        val choose = ScanMessage.ChooseFace(listOf(FaceCandidate(Vec2(0.5, 0.5), 0.05)), view = 1)
        assertEquals(ScanMessage.FaceMismatch, afterScan(choose, hinted = true))
        assertEquals(choose, afterScan(choose, hinted = false))
        assertEquals(ScanMessage.FaceNotFound, afterScan(ScanMessage.FaceNotFound, hinted = true))
    }
}
