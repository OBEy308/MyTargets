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

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException

/** [NewPhotos] from the device's MediaStore; reads only, never writes the gallery. */
class MediaStoreNewPhotos(context: Context) : NewPhotos {

    private val resolver = context.applicationContext.contentResolver

    override suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto> = withContext(Dispatchers.IO) {
        val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val inDcim = if (q) "${Media.RELATIVE_PATH} LIKE 'DCIM/%'" else "${Media.DATA} LIKE '%/DCIM/%'"
        val selection = "$inDcim AND ((${Media.DATE_TAKEN} BETWEEN ? AND ?) OR " +
            "((${Media.DATE_TAKEN} IS NULL OR ${Media.DATE_TAKEN} = 0) AND ${Media.DATE_ADDED} BETWEEN ? AND ?))"
        val args = arrayOf(from.toString(), to.toString(), (from / 1000).toString(), (to / 1000 + 1).toString())
        val projection = listOfNotNull(
            Media._ID, Media.DATE_TAKEN, Media.DATE_ADDED, Media.DISPLAY_NAME, if (q) Media.IS_PENDING else null
        ).toTypedArray()
        val cursor: Cursor? = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> resolver.query(
                Media.EXTERNAL_CONTENT_URI, projection,
                Bundle().apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                },
                null
            )
            q -> @Suppress("DEPRECATION") resolver.query(
                MediaStore.setIncludePending(Media.EXTERNAL_CONTENT_URI), projection, selection, args, null
            )
            else -> resolver.query(Media.EXTERNAL_CONTENT_URI, projection, selection, args, null)
        }
        cursor?.use { c ->
            val photos = mutableListOf<GalleryPhoto>()
            while (c.moveToNext()) {
                val taken = c.getLong(1).takeIf { it > 0 } ?: (c.getLong(2) * 1000)
                photos += GalleryPhoto(
                    id = c.getLong(0),
                    takenAt = taken,
                    displayName = c.getString(3) ?: "",
                    pending = q && c.getInt(4) != 0
                )
            }
            photos
        } ?: emptyList()
    }

    override suspend fun copyTo(photo: GalleryPhoto, dir: File): File? = withContext(Dispatchers.IO) {
        val target = File(dir, "burst-${photo.id}.jpg")
        try {
            dir.mkdirs()
            val input = resolver.openInputStream(ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, photo.id))
                ?: return@withContext null
            input.use { source -> target.outputStream().use { source.copyTo(it) } }
            target
        } catch (e: IOException) {
            Timber.w("Photograph %d could not be copied: %s", photo.id, e.javaClass.simpleName)
            target.delete()
            null
        } catch (e: SecurityException) {
            Timber.w("Photograph %d may not be read: %s", photo.id, e.javaClass.simpleName)
            target.delete()
            null
        }
    }
}
