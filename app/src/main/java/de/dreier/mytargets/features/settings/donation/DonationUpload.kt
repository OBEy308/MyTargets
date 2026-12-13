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

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import de.dreier.mytargets.BuildConfig
import de.dreier.mytargets.app.ApplicationInstance
import de.dreier.mytargets.base.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Sends a data donation to the OpenCloud file drop: one HTTP PUT of the ZIP
 * with the link password (docs/design/2026-12-13-data-donation-design.md).
 * The whole donation lives in this package so it can be removed in one go.
 */
object DonationUpload {

    sealed interface Result {
        object Done : Result

        /** [httpCode] is null when no answer came (no network). */
        data class Failed(val httpCode: Int?, val message: String) : Result {
            /** The link was revoked or replaced; trying again will not help. */
            val linkClosed: Boolean get() = httpCode in CLOSED_CODES
        }
    }

    private val CLOSED_CODES = setOf(401, 403, 404)
    private const val INSTALL_ID_KEY = "donation_install_id"
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun fileName(installId: String, now: LocalDateTime): String = "mytargets-$installId-${now.format(STAMP)}.zip"

    /** Random, made once per installation; groups the donations of one phone without naming it. */
    fun installId(prefs: SharedPreferences): String {
        prefs.getString(INSTALL_ID_KEY, null)?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "").take(8)
        prefs.edit().putString(INSTALL_ID_KEY, id).apply()
        return id
    }

    /** Streams [zip] from disk; blocking, call it off the main thread. */
    fun upload(client: OkHttpClient, baseUrl: String, password: String, name: String, zip: File): Result {
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/" + name)
            .header("Authorization", Credentials.basic("public", password))
            .put(zip.asRequestBody("application/zip".toMediaType()))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) Result.Done else Result.Failed(response.code, "HTTP ${response.code}")
            }
        } catch (e: IOException) {
            Result.Failed(null, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Packs and sends everything; the ZIP is gone afterwards either way. */
    suspend fun donate(context: Context): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        app.cacheDir.listFiles { f -> f.name.startsWith(DonationPackage.PREFIX) }?.forEach { it.delete() }
        val images = ApplicationInstance.db.imageDAO().loadAllFileNames().map { File(app.filesDir, it) }
        val zip = try {
            // An exclusive transaction keeps writers out while the file is copied.
            DonationPackage.build(app.getDatabasePath(AppDatabase.DATABASE_FILE_NAME), images, app.cacheDir) { from, to ->
                ApplicationInstance.db.runInTransaction { from.copyTo(to, overwrite = true) }
            }
        } catch (e: Exception) {
            return@withContext Result.Failed(null, e.message ?: e.javaClass.simpleName)
        }
        try {
            val name = fileName(installId(PreferenceManager.getDefaultSharedPreferences(app)), LocalDateTime.now())
            val client = OkHttpClient.Builder().writeTimeout(5, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build()
            upload(client, BuildConfig.DONATION_URL, BuildConfig.DONATION_PASSWORD, name, zip)
        } finally {
            zip.delete()
        }
    }
}
