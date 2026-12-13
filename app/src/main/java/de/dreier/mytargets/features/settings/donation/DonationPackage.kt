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
import androidx.exifinterface.media.ExifInterface
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The donation ZIP in the backup layout (data.db plus the image files, without the leading slash Android 14 refuses), built
 * from a copy of the database without the training location and the
 * signatures. The device data is never touched (data donation design).
 */
object DonationPackage {

    /** Temp files of a donation start with this; [DonationUpload] clears leftovers. */
    const val PREFIX = "donation-"

    /**
     * Only the app's own scan copies (re-encoded, see EndPhotoStore), and of
     * those none that carries a location: photos attached by hand keep their
     * camera EXIF, GPS included, and stay on the phone.
     */
    private fun donatable(file: File): Boolean {
        if (!file.isFile || !file.name.startsWith("scan-")) return false
        return try {
            val exif = ExifInterface(file.path)
            GPS_TAGS.none { exif.getAttribute(it) != null }
        } catch (e: IOException) {
            false
        }
    }

    /** Returns the ZIP in [cacheDir]; the caller deletes it. Missing images are skipped. */
    @Throws(IOException::class)
    fun build(
        dbFile: File,
        imageFiles: List<File>,
        cacheDir: File,
        copyDatabase: (from: File, to: File) -> Unit = { from, to -> from.copyTo(to, overwrite = true) }
    ): File {
        val copy = File.createTempFile(PREFIX, ".db", cacheDir)
        val zip = File.createTempFile(PREFIX, ".zip", cacheDir)
        try {
            copyDatabase(dbFile, copy)
            SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                // Overwrite what is erased and drop free pages, whatever the
                // phone's SQLite was built with.
                db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
                db.execSQL("UPDATE Training SET location = '', archerSignatureId = NULL, witnessSignatureId = NULL")
                db.execSQL("DELETE FROM Signature")
                db.execSQL("VACUUM")
            }
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use { out ->
                out.putNextEntry(ZipEntry("data.db"))
                copy.inputStream().use { it.copyTo(out) }
                for (file in imageFiles.filter(::donatable)) {
                    out.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { it.copyTo(out) }
                }
            }
            return zip
        } catch (e: Exception) {
            zip.delete()
            throw if (e is IOException) e else IOException(e.message, e)
        } finally {
            for (suffix in listOf("", "-journal", "-wal", "-shm")) File(copy.path + suffix).delete()
        }
    }

    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE
    )
}
