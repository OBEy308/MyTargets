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

package de.dreier.mytargets.features.settings.donation

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * The ZIP of a data donation (data donation design): the backup layout, from
 * a copy of the database without place and signatures; the device keeps its data.
 */
@RunWith(AndroidJUnit4::class)
class DonationPackageDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File
    private lateinit var cache: File
    private lateinit var db: File
    private lateinit var photo: File
    private lateinit var missing: File

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "donation-package-test").apply { deleteRecursively(); mkdirs() }
        cache = File(dir, "cache").apply { mkdirs() }
        db = File(dir, "database.db")
        SQLiteDatabase.openOrCreateDatabase(db, null).use {
            it.execSQL("CREATE TABLE Training (id INTEGER PRIMARY KEY, title TEXT, location TEXT, archerSignatureId INTEGER, witnessSignatureId INTEGER)")
            it.execSQL("CREATE TABLE Signature (id INTEGER PRIMARY KEY, name TEXT, bitmap BLOB)")
            it.execSQL("INSERT INTO Signature VALUES (1, 'Max', x'00'), (2, 'Erika', x'01')")
            it.execSQL("INSERT INTO Training VALUES (1, 'Halle', 'Hannover', 1, 2)")
        }
        photo = File(dir, "scan-burst-1-1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        missing = File(dir, "scan-burst-1-2.jpg")
    }

    private fun build() = DonationPackage.build(db, listOf(photo, missing), cache)

    @Test
    fun packageStripsLocationAndSignatures() {
        val zip = build()

        val donated = File(dir, "donated.db")
        ZipFile(zip).use { z -> z.getInputStream(z.getEntry("data.db")).use { input -> donated.outputStream().use { input.copyTo(it) } } }
        SQLiteDatabase.openDatabase(donated.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
            d.rawQuery("SELECT location, archerSignatureId, witnessSignatureId, title FROM Training", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0).orEmpty()).isEmpty()
                assertThat(c.isNull(1)).isTrue()
                assertThat(c.isNull(2)).isTrue()
                assertThat(c.getString(3)).isEqualTo("Halle")
            }
            d.rawQuery("SELECT COUNT(*) FROM Signature", null).use { c ->
                c.moveToFirst()
                assertThat(c.getInt(0)).isEqualTo(0)
            }
        }
    }

    @Test
    fun packageLeavesDeviceDataUntouched() {
        build()

        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
            d.rawQuery("SELECT location, archerSignatureId FROM Training", null).use { c ->
                c.moveToFirst()
                assertThat(c.getString(0)).isEqualTo("Hannover")
                assertThat(c.getInt(1)).isEqualTo(1)
            }
            d.rawQuery("SELECT COUNT(*) FROM Signature", null).use { c ->
                c.moveToFirst()
                assertThat(c.getInt(0)).isEqualTo(2)
            }
        }
        assertThat(photo.readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test
    fun packageSkipsMissingImages() {
        val zip = build()

        ZipFile(zip).use { z ->
            assertThat(z.entries().toList().map { it.name }).containsExactly("data.db", "scan-burst-1-1.jpg")
        }
    }

    @Test
    fun packageCleansUp() {
        val zip = build()

        assertThat(cache.listFiles()!!.map { it.name }).containsExactly(zip.name)
    }

    @Test
    fun packageLeavesOutPhotosThatAreNoScanCopiesOrCarryALocation() {
        val located = jpeg("scan-burst-2-1.jpg").also { ExifInterface(it.path).apply { setLatLong(52.0, 9.0); saveAttributes() } }
        val attached = jpeg("IMG_20261213_120000.jpg")

        val zip = DonationPackage.build(db, listOf(photo, located, attached), cache)

        ZipFile(zip).use { z ->
            assertThat(z.entries().toList().map { it.name }).containsExactly("data.db", "scan-burst-1-1.jpg")
        }
    }

    private fun jpeg(name: String): File = File(dir, name).apply {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
    }

    @Test
    fun packageKeepsNoErasedBytes() {
        val zip = build()

        val raw = ZipFile(zip).use { z -> z.getInputStream(z.getEntry("data.db")).use { it.readBytes() } }
        val text = String(raw, Charsets.ISO_8859_1)
        assertThat(text).doesNotContain("Hannover")
        assertThat(text).doesNotContain("Erika")
    }

    @Test
    fun packageCopiesTheDatabaseThroughTheGivenCopier() {
        var copies = 0
        DonationPackage.build(db, listOf(photo), cache) { from, to -> copies++; from.copyTo(to, overwrite = true) }

        assertThat(copies).isEqualTo(1)
    }
}
