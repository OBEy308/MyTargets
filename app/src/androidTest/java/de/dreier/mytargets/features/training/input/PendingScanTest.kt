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

import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.dreier.mytargets.detection.geometry.Vec2
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingScanTest {

    @Test
    fun aScanWithTheCameraOpenSurvivesTheBundle() {
        val scan = PendingScan(endId = 42, photos = emptyList(), capturing = true)

        assertThat(PendingScan.fromBundle(throughParcel(scan.toBundle()))).isEqualTo(scan)
    }

    @Test
    fun aScanWithPhotoAndStoredCopySurvivesTheBundle() {
        val scan = PendingScan(endId = 42, photos = listOf(PendingPhoto("/data/cache/EasyImage/a.jpg", "scan-a.jpg")), capturing = false)

        assertThat(PendingScan.fromBundle(throughParcel(scan.toBundle()))).isEqualTo(scan)
    }

    @Test
    fun capturingWithPhotosSurvivesTheBundle() {
        val scan = PendingScan(
            endId = 42,
            photos = listOf(PendingPhoto("/a.jpg", "scan-a.jpg"), PendingPhoto("/b.jpg", null)),
            capturing = true
        )

        assertThat(PendingScan.fromBundle(throughParcel(scan.toBundle()))).isEqualTo(scan)
    }

    @Test
    fun startedAtSurvivesTheBundle() {
        val scan = PendingScan(endId = 42, photos = emptyList(), capturing = true, startedAt = 1_796_826_508_412L)

        assertThat(PendingScan.fromBundle(throughParcel(scan.toBundle()))).isEqualTo(scan)
    }

    @Test
    fun anOldBundleHasNoStartedAt() {
        val old = Bundle().apply {
            putLong("end_id", 42)
            putStringArray("original_paths", emptyArray())
            putBoolean("capturing", true)
        }

        assertThat(PendingScan.fromBundle(old)!!.startedAt).isNull()
    }

    @Test
    fun hintIndexSurvivesTheBundle() {
        val scan = PendingScan(
            endId = 42,
            photos = listOf(PendingPhoto("/a.jpg", null), PendingPhoto("/b.jpg", null)),
            capturing = false,
            faceHint = Vec2(0.4, 0.6),
            hintIndex = 1
        )

        assertThat(PendingScan.fromBundle(throughParcel(scan.toBundle()))).isEqualTo(scan)
    }

    @Test
    fun oldSingleKeysAreRead() {
        val old = Bundle().apply {
            putLong("end_id", 42)
            putString("original_path", "/a.jpg")
            putString("stored_image_name", "scan-a.jpg")
        }

        assertThat(PendingScan.fromBundle(old)).isEqualTo(
            PendingScan(42, listOf(PendingPhoto("/a.jpg", "scan-a.jpg")), capturing = false)
        )
    }

    @Test
    fun noBundleMeansNoScan() {
        assertThat(PendingScan.fromBundle(null)).isNull()
        assertThat(PendingScan.fromBundle(Bundle())).isNull()
    }

    /** What process death does to a saved state: written to a parcel and read back. */
    private fun throughParcel(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            return parcel.readBundle(javaClass.classLoader)!!
        } finally {
            parcel.recycle()
        }
    }
}
