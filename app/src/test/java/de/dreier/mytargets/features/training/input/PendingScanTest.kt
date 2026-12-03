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
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The flat form an open face choice takes in the Bundle, without Android. */
class PendingScanTest {

    private fun roundTrip(candidates: List<FaceCandidate>?): List<FaceCandidate>? {
        val p = PendingScan(endId = 7L, photos = listOf(PendingPhoto("/x.jpg", "s.jpg")), capturing = false, candidates = candidates)
        return PendingScan.candidatesOf(p.candidateValues())
    }

    @Test
    fun noOpenChoiceStaysNone() {
        assertNull(roundTrip(null))
    }

    @Test
    fun anEmptyListComesBackEmpty() {
        assertEquals(emptyList(), roundTrip(emptyList()))
    }

    @Test
    fun oneCandidateComesBack() {
        val one = listOf(FaceCandidate(Vec2(0.25, 0.75), 0.04))
        assertEquals(one, roundTrip(one))
    }

    @Test
    fun threeCandidatesComeBackInOrder() {
        val three = listOf(
            FaceCandidate(Vec2(0.2, 0.5), 0.03),
            FaceCandidate(Vec2(0.5, 0.45), 0.05),
            FaceCandidate(Vec2(0.8, 0.5), 0.031)
        )
        assertEquals(three, roundTrip(three))
    }

    private val empty = PendingScan(endId = 7L, photos = emptyList(), capturing = true)

    @Test
    fun withPhotoAppendsAndKeepsCapturing() {
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg")
        assertEquals(listOf(PendingPhoto("/a.jpg", null), PendingPhoto("/b.jpg", null)), p.photos)
        assertEquals(true, p.capturing)
        assertEquals(false, p.copy(capturing = false).withPhoto("/c.jpg").capturing)
    }

    @Test
    fun keepingPresentWithAllThereIsUnchanged() {
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg")
        assertEquals(p, p.keepingPresent { true })
        assertEquals(empty, empty.keepingPresent { false })
    }

    @Test
    fun keepingPresentWithNoneLeftIsNull() {
        assertNull(empty.withPhoto("/a.jpg").withPhoto("/b.jpg").keepingPresent { false })
    }

    @Test
    fun keepingPresentRenumbersTheHint() {
        val hint = Vec2(0.1, 0.2)
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg").withPhoto("/c.jpg")
            .copy(faceHint = hint, hintIndex = 2)
        val kept = p.keepingPresent { it != "/a.jpg" }!!
        assertEquals(listOf("/b.jpg", "/c.jpg"), kept.photos.map { it.originalPath })
        assertEquals(hint, kept.faceHint)
        assertEquals(1, kept.hintIndex)
    }

    @Test
    fun keepingPresentDropsAChoiceOnAMissingPhoto() {
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg")
            .copy(candidates = listOf(FaceCandidate(Vec2(0.5, 0.5), 0.05)), hintIndex = 0)
        val kept = p.keepingPresent { it != "/a.jpg" }!!
        assertEquals(listOf("/b.jpg"), kept.photos.map { it.originalPath })
        assertNull(kept.candidates)
        assertNull(kept.faceHint)
        assertNull(kept.hintIndex)
    }

    @Test
    fun withStoredNamesOnlyThatPhoto() {
        val p = empty.withPhoto("/a.jpg").withPhoto("/b.jpg").withStored("/b.jpg", "s-b.jpg")
        assertEquals(listOf(PendingPhoto("/a.jpg", null), PendingPhoto("/b.jpg", "s-b.jpg")), p.photos)
    }

    @Test
    fun fullAtSix() {
        var p = empty
        for (i in 1..5) p = p.withPhoto("/$i.jpg")
        assertEquals(false, p.full)
        p = p.withPhoto("/6.jpg")
        assertEquals(true, p.full)
        assertEquals(6, PendingScan.MAX_PHOTOS)
    }
}
