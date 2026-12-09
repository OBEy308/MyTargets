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

import android.Manifest
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.google.common.truth.Truth.assertThat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** The real gallery: finds a photograph under DCIM and copies it byte for byte, leaves it alone. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class MediaStoreNewPhotosTest {

    @get:Rule
    val photos: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val bytes = Random(5).nextBytes(1024)

    private fun insert(relativePath: String, takenAt: Long): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "burst-test-$takenAt.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.DATE_TAKEN, takenAt)
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        return uri
    }

    @Test
    fun aPhotoInDcimIsFoundAndCopied() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        val uri = insert("DCIM/MyTargetsTest/", now)
        val dir = File(context.cacheDir, "burst-test").apply { mkdirs() }
        try {
            val found = MediaStoreNewPhotos(context).takenBetween(now - 2000, now + 1000)
            val photo = found.singleOrNull { it.displayName == "burst-test-$now.jpg" }
            assertThat(photo).isNotNull()
            val copy = MediaStoreNewPhotos(context).copyTo(photo!!, File(dir, "copy.jpg"))
            assertThat(copy).isNotNull()
            assertThat(copy!!.readBytes()).isEqualTo(bytes)
            // The gallery photograph is still there.
            context.contentResolver.openInputStream(uri)!!.use { assertThat(it.readBytes()).isEqualTo(bytes) }
        } finally {
            context.contentResolver.delete(uri, null, null)
            dir.deleteRecursively()
        }
    }

    @Test
    fun aPictureOutsideDcimIsIgnored() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        val uri = insert("Pictures/MyTargetsTest/", now)
        try {
            val found = MediaStoreNewPhotos(context).takenBetween(now - 2000, now + 1000)
            assertThat(found.map { it.displayName }).doesNotContain("burst-test-$now.jpg")
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }
}
