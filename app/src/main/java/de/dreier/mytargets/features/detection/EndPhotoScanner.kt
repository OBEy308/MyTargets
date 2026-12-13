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

package de.dreier.mytargets.features.detection

import android.content.Context
import de.dreier.mytargets.detection.DetectionRequests
import de.dreier.mytargets.detection.arrows.DecodedView
import de.dreier.mytargets.detection.arrows.ViewInput
import de.dreier.mytargets.detection.geometry.CameraIntrinsics
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.shared.models.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * The one entry point 8b calls (app integration 8a): photographs, face and end
 * size in, a ScanOutcome out. Runs on Dispatchers.Default; detections run one
 * at a time on the one detector of the process, and the photographs of one
 * scan are decoded one after the other, when their turn comes (multi-photo
 * design, Schnittstelle). Nothing a photo can do reaches the caller as an
 * exception; only a non-positive [shotsPerEnd] or an empty photo list does,
 * because that is the caller's error, not the photo's. A photo that cannot be
 * read is left out; when none can, the outcome is PhotoUnreadable. Cancellation
 * is honoured up to each photograph's forward pass: a scan cancelled while it
 * waited, loaded or decoded throws CancellationException; one cancelled during
 * a forward pass finishes that pass, because OpenCV cannot be interrupted.
 */
class EndPhotoScanner internal constructor(private val holder: DetectorHolder<LoadedDetector>) {

    /**
     * @param photos the photographs of one end, at least one
     * @param faceHint the face the user chose on photograph [hintIndex]; null for the first scan
     */
    suspend fun scan(
        photos: List<File>,
        target: Target,
        shotsPerEnd: Int,
        faceHint: Vec2? = null,
        hintIndex: Int? = null
    ): ScanOutcome =
        withContext(Dispatchers.Default) {
            require(photos.isNotEmpty()) { "a scan needs at least one photo" }
            require(shotsPerEnd > 0) { "an end has at least one shot, got $shotsPerEnd" }
            if (!ScanSupport.supports(target)) return@withContext ScanOutcome.Unsupported
            holder.withLoaded(onLoadFailure = { ScanOutcome.ModelUnavailable(it) }) { loaded ->
                scanWith(loaded, photos, shotsPerEnd, faceHint, hintIndex)
            }
        }

    private suspend fun scanWith(
        loaded: LoadedDetector,
        photos: List<File>,
        shotsPerEnd: Int,
        faceHint: Vec2?,
        hintIndex: Int?
    ): ScanOutcome {
        val context = currentCoroutineContext()
        val views = photos.mapIndexed { i, photo ->
            ViewInput(faceHint = faceHint.takeIf { i == hintIndex }) {
                // Between photographs, not inside a forward pass: the next one is not decoded once cancelled.
                context.ensureActive()
                try {
                    PhotoInput.read(photo).let { DecodedView(it.image, it.intrinsics) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An unreadable photo counts like one that does not register (decision 9):
                    // left out, the others still count; when none can be read, PhotoUnreadable.
                    Timber.w(e, "Photograph %d of the scan could not be decoded, leaving it out", i + 1)
                    null
                } catch (e: OutOfMemoryError) {
                    Timber.w(e, "Out of memory decoding photograph %d of the scan, leaving it out", i + 1)
                    null
                }
            }
        }
        // Each view replaces the intrinsics with its own photograph's.
        val template = DetectionRequests.waFull(shotsPerEnd, CameraIntrinsics.approximate(1, 1))
        return try {
            context.ensureActive()
            ScanOutcomes.of(loaded.detector.detectViews(views, template), loaded.modelName)
        } catch (e: CancellationException) {
            // A cancelled scan is the caller's doing, not a failed detection.
            throw e
        } catch (e: Exception) {
            // CvException from OpenCV, IllegalStateException from a failed forward pass,
            // IllegalArgumentException from a require inside the pipeline, or a plain
            // java.lang.Exception that OpenCV's JNI throws for a non-cv native exception
            // (e.g. std::bad_alloc, confirmed in libopencv_java4.so 4.14.0): all "the
            // detection broke off", none a reason to crash on a photo. Decoding errors
            // never come here: the view's open() leaves that photo out.
            ScanOutcome.ScanFailed(e)
        } catch (e: OutOfMemoryError) {
            ScanOutcome.ScanFailed(e)
        }
    }

    companion object {
        @Volatile
        private var instance: EndPhotoScanner? = null

        fun get(context: Context): EndPhotoScanner = instance ?: synchronized(this) {
            // Read applicationContext now and capture only that: the holder's load lambda
            // otherwise keeps whatever context (possibly an Activity) the first caller passed
            // alive for the life of the process.
            val app = context.applicationContext
            instance ?: EndPhotoScanner(DetectorHolder { ModelLoading.load(app) })
                .also { instance = it }
        }
    }
}
