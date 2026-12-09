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

import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which gallery photographs a burst scan takes, and how long it waits for them; without Android. */
class NewPhotosTest {

    private fun photo(takenAt: Long, pending: Boolean = false, id: Long = takenAt) =
        GalleryPhoto(id, takenAt, "IMG_$takenAt.jpg", pending)

    /** A gallery that answers each query with the next list of [answers], the last one for ever. */
    private class FakeGallery(private val answers: List<List<GalleryPhoto>>) : NewPhotos {
        var queries = 0
        override suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto> =
            answers[minOf(queries++, answers.size - 1)].filter { it.takenAt in from..to }

        override suspend fun copyTo(photo: GalleryPhoto, target: File): File? = null
    }

    /** A clock that only moves when the code under test sleeps. */
    private class FakeClock(var now: Long) {
        val sleep: suspend (Long) -> Unit = { now += it }
    }

    private fun await(gallery: NewPhotos, clock: FakeClock, startedAt: Long = 10_000, returnedAt: Long = 20_000) =
        runBlocking { awaitScanPhotos(gallery, startedAt, returnedAt, { clock.now }, clock.sleep) }

    @Test
    fun aPhotoFromBeforeTheScanIsLeftOut() {
        val chosen = selectScanPhotos(listOf(photo(7_999), photo(8_000), photo(12_000)), 10_000, 20_000)
        assertEquals(listOf(8_000L, 12_000L), chosen.photos.map { it.takenAt })
    }

    @Test
    fun aPhotoAfterTheReturnIsLeftOut() {
        val chosen = selectScanPhotos(listOf(photo(20_000), photo(20_001)), 10_000, 20_000)
        assertEquals(listOf(20_000L), chosen.photos.map { it.takenAt })
    }

    @Test
    fun theyComeOldestFirst() {
        val chosen = selectScanPhotos(listOf(photo(15_000), photo(11_000), photo(13_000)), 10_000, 20_000)
        assertEquals(listOf(11_000L, 13_000L, 15_000L), chosen.photos.map { it.takenAt })
    }

    @Test
    fun moreThanSixKeepTheLastSix() {
        val chosen = selectScanPhotos((11..18).map { photo(it * 1_000L) }, 10_000, 20_000)
        assertEquals(8, chosen.taken)
        assertEquals(6, chosen.photos.size)
        assertEquals(13_000L, chosen.photos.first().takenAt)
    }

    @Test
    fun pendingPhotosAreNotTaken() {
        val chosen = selectScanPhotos(listOf(photo(11_000), photo(12_000, pending = true)), 10_000, 20_000)
        assertEquals(listOf(11_000L), chosen.photos.map { it.takenAt })
        assertEquals(1, chosen.taken)
    }

    @Test
    fun readyPhotosAreTakenWithoutLongWaiting() {
        val clock = FakeClock(20_000)
        val chosen = await(FakeGallery(listOf(listOf(photo(11_000), photo(12_000)))), clock)
        assertEquals(2, chosen.photos.size)
        assertTrue(clock.now - 20_000 <= STABLE_MS + POLL_MS, "waited ${clock.now - 20_000} ms")
    }

    @Test
    fun aLatePhotoIsWaitedFor() {
        val clock = FakeClock(20_000)
        val gallery = FakeGallery(
            listOf(
                listOf(photo(11_000), photo(12_000), photo(13_000, pending = true)),
                listOf(photo(11_000), photo(12_000), photo(13_000))
            )
        )
        val chosen = await(gallery, clock)
        assertEquals(listOf(11_000L, 12_000L, 13_000L), chosen.photos.map { it.takenAt })
        assertTrue(clock.now - 20_000 >= STABLE_MS)
    }

    @Test
    fun aPhotoThatAppearsLateIsWaitedFor() {
        val clock = FakeClock(20_000)
        val two = listOf(photo(11_000), photo(12_000))
        val gallery = FakeGallery(listOf(two, two + photo(13_000)))
        assertEquals(3, await(gallery, clock).photos.size)
    }

    @Test
    fun nothingFoundGivesUpAfterThreeSeconds() {
        val clock = FakeClock(20_000)
        val chosen = await(FakeGallery(listOf(emptyList())), clock)
        assertTrue(chosen.photos.isEmpty())
        val waited = clock.now - 20_000
        assertTrue(waited >= MAX_WAIT_MS && waited < MAX_WAIT_MS + POLL_MS, "waited $waited ms")
    }

    @Test
    fun aStillPendingPhotoIsDroppedAtTheLimit() {
        val clock = FakeClock(20_000)
        val chosen = await(FakeGallery(listOf(listOf(photo(11_000), photo(12_000, pending = true)))), clock)
        assertEquals(listOf(11_000L), chosen.photos.map { it.takenAt })
        assertTrue(clock.now - 20_000 >= MAX_WAIT_MS)
    }

    @Test
    fun theQueryReachesBackTwoSeconds() {
        val clock = FakeClock(20_000)
        val chosen = await(FakeGallery(listOf(listOf(photo(8_500)))), clock)
        assertEquals(listOf(8_500L), chosen.photos.map { it.takenAt })
    }

    @Test
    fun theSameGalleryPhotoInTwoScansGetsTwoNames() {
        // The stored end image is named after the copy: one name per scan, or two ends share a file.
        assertTrue(scanCopyName(startedAt = 1_000, id = 5) != scanCopyName(startedAt = 2_000, id = 5))
    }

    @Test
    fun aRecollectOfTheSameScanKeepsTheName() {
        assertEquals(scanCopyName(startedAt = 1_000, id = 5), scanCopyName(startedAt = 1_000, id = 5))
    }
}
