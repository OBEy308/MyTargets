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

import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/** The upload of a data donation to the OpenCloud file drop (data donation design). */
class DonationUploadTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient()
    private lateinit var zip: File

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
        zip = File.createTempFile("donation", ".zip").apply { writeBytes(ByteArray(1024) { it.toByte() }) }
    }

    @After
    fun stop() {
        server.shutdown()
        zip.delete()
    }

    private fun baseUrl() = server.url("/drop/").toString()

    @Test
    fun fileNameHasIdAndTimestamp() {
        assertEquals(
            "mytargets-a1b2c3d4-20261213-150405.zip",
            DonationUpload.fileName("a1b2c3d4", LocalDateTime.of(2026, 12, 13, 15, 4, 5))
        )
    }

    @Test
    fun uploadPutsWithBasicAuth() {
        server.enqueue(MockResponse().setResponseCode(201))

        val result = DonationUpload.upload(client, baseUrl(), "p&]~`", "mytargets-x.zip", zip)

        assertEquals(DonationUpload.Result.Done, result)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/drop/mytargets-x.zip", request.path)
        assertEquals(Credentials.basic("public", "p&]~`"), request.getHeader("Authorization"))
    }

    @Test
    fun uploadReportsRevokedLink() {
        for (code in listOf(401, 404)) {
            server.enqueue(MockResponse().setResponseCode(code))

            val result = DonationUpload.upload(client, baseUrl(), "p", "mytargets-x.zip", zip)

            assertTrue("$code gave $result", result is DonationUpload.Result.Failed)
            assertEquals(code, (result as DonationUpload.Result.Failed).httpCode)
        }
    }

    @Test
    fun uploadReportsNoNetwork() {
        val url = baseUrl()
        server.shutdown()

        val result = DonationUpload.upload(client, url, "p", "mytargets-x.zip", zip)

        assertTrue("gave $result", result is DonationUpload.Result.Failed)
        assertEquals(null, (result as DonationUpload.Result.Failed).httpCode)
    }

    @Test
    fun uploadStreamsFromFile() {
        val big = File.createTempFile("donation-big", ".zip")
        try {
            big.outputStream().use { out -> repeat(5) { out.write(ByteArray(1024 * 1024) { 7 }) } }
            server.enqueue(MockResponse().setResponseCode(201))

            DonationUpload.upload(client, baseUrl(), "p", "mytargets-big.zip", big)

            assertEquals(big.length(), server.takeRequest().bodySize)
        } finally {
            big.delete()
        }
    }

    @Test
    fun linkClosedForRevokedCodesOnly() {
        // 401/403/404: the drop link was revoked or replaced; others are a hiccup.
        assertTrue(DonationUpload.Result.Failed(401, "").linkClosed)
        assertTrue(DonationUpload.Result.Failed(403, "").linkClosed)
        assertTrue(DonationUpload.Result.Failed(404, "").linkClosed)
        assertEquals(false, DonationUpload.Result.Failed(500, "").linkClosed)
        assertEquals(false, DonationUpload.Result.Failed(null, "").linkClosed)
    }
}
