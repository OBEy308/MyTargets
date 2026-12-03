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

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.shared.models.Target
import de.dreier.mytargets.shared.targets.models.WAFull
import de.dreier.mytargets.shared.targets.models.WAVertical3Spot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import java.io.File
import java.io.IOException
import kotlin.math.hypot

/**
 * The scanner in the real APK on a real phone (app integration 8a): the model
 * from the app's assets, OpenCV from the AAR, imread with EXIF. The expected
 * shots are the PC reference of ScanReferenceRun in :detection; the photo is
 * a corpus photo that is not in git (README next to this directory).
 */
@RunWith(AndroidJUnit4::class)
class EndPhotoScannerDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scanner = EndPhotoScanner.get(context)
    private val waFull = Target(WAFull.ID, 0)

    @Before
    // The orchestrator gives every method its own process, and aReducedDecodeKeepsTheExifRotation
    // reads without a scan loading OpenCV first.
    fun loadOpenCv() {
        assertWithMessage("OpenCV's native library did not load").that(OpenCVLoader.initLocal()).isTrue()
    }

    private fun corpusPhoto(): File {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val file = File(context.cacheDir, "$VIEW.jpg")
        try {
            testAssets.open("scan/$VIEW.jpg").use { input -> file.outputStream().use { input.copyTo(it) } }
        } catch (e: IOException) {
            assumeTrue("scan/$VIEW.jpg is not in the test assets, see app/src/androidTest/README.md", false)
        }
        return file
    }

    @Test
    // Explicit Unit return type: the block's last statement is Log.i, which returns Int, and
    // without this JUnit4's instrumentation runner rejects the whole class at "should be void"
    // (confirmed on-device, plan 8a Task 6) before any test method runs.
    fun scansTheCorpusPhotoLikeThePc(): Unit = runBlocking {
        val photo = corpusPhoto()
        val started = SystemClock.elapsedRealtime()
        val outcome = scanner.scan(listOf(photo), waFull, 6)
        val millis = SystemClock.elapsedRealtime() - started
        Log.i(TAG, "scan of $VIEW took $millis ms (first call includes loading), native heap ${Debug.getNativeHeapAllocatedSize() shr 20} MB")

        assertThat(outcome).isInstanceOf(ScanOutcome.Detected::class.java)
        val detected = outcome as ScanOutcome.Detected
        assertThat(detected.modelName).isEqualTo(ModelLoading.MODEL_NAME)
        val result = detected.result
        assertThat(result.failure).isNull()
        // Rotated by imread from EXIF 6: raw 4000 x 2252.
        assertThat(result.face!!.imageWidth).isEqualTo(2252)
        assertThat(result.face!!.imageHeight).isEqualTo(4000)
        assertThat(result.shots).hasSize(REFERENCE.size)
        val deviations = REFERENCE.map { (x, y) -> result.shots.minOf { hypot(it.x - x, it.y - y) } }
        Log.i(TAG, "largest deviation from the PC reference: %.5f".format(deviations.max()))
        for (i in REFERENCE.indices) {
            val (x, y) = REFERENCE[i]
            // OpenCV 4.14 on the phone against 4.9 on the PC: registration and network may differ in the last digits.
            assertWithMessage("a shot near the PC's ($x, $y)").that(deviations[i]).isAtMost(0.01)
        }

        val again = SystemClock.elapsedRealtime()
        scanner.scan(listOf(photo), waFull, 6)
        Log.i(TAG, "second scan took ${SystemClock.elapsedRealtime() - again} ms, native heap ${Debug.getNativeHeapAllocatedSize() shr 20} MB")
    }

    @Test
    fun aReducedDecodeKeepsTheExifRotation() {
        val decoded = PhotoInput.read(corpusPhoto(), 2)
        try {
            // libjpeg scales by 1/2 rounding up; 2252 and 4000 are even.
            assertThat(decoded.image.cols()).isEqualTo(1126)
            assertThat(decoded.image.rows()).isEqualTo(2000)
        } finally {
            decoded.image.release()
        }
    }

    @Test
    fun aPhotoWithoutAFaceIsDetectedAsNotFound() = runBlocking {
        val grey = File(context.cacheDir, "grey.jpg")
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF808080.toInt()) }
        grey.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()

        val outcome = scanner.scan(listOf(grey), waFull, 6)

        assertThat(outcome).isInstanceOf(ScanOutcome.Detected::class.java)
        assertThat((outcome as ScanOutcome.Detected).result.failure).isEqualTo(DetectionFailure.FACE_NOT_FOUND)
        assertThat(outcome.result.face).isNull()
    }

    @Test
    fun aFileThatIsNoImageIsUnreadable() = runBlocking {
        val text = File(context.cacheDir, "not-an-image.jpg").apply { writeText("not an image") }

        assertThat(scanner.scan(listOf(text), waFull, 6)).isInstanceOf(ScanOutcome.PhotoUnreadable::class.java)
    }

    @Test
    fun anotherFaceIsUnsupported() = runBlocking {
        val threeSpot = Target(WAVertical3Spot.ID, 0)

        assertThat(scanner.scan(listOf(File("unused.jpg")), threeSpot, 3)).isSameInstanceAs(ScanOutcome.Unsupported)
    }

    @Test
    fun aScanCancelledBeforeTheForwardPassDoesNotRunIt(): Unit = runBlocking {
        val photo = corpusPhoto()
        val started = SystemClock.elapsedRealtime()

        // Every method runs in its own process, so this call has to load the model first.
        val outcome = withTimeoutOrNull(CANCEL_AFTER_MS) { scanner.scan(listOf(photo), waFull, 6) }

        val millis = SystemClock.elapsedRealtime() - started
        Log.i(TAG, "scan cancelled after $CANCEL_AFTER_MS ms returned after $millis ms")
        assertThat(outcome).isNull()
        // Loading takes about 0.2 s and decoding 0.1 s on the S25 (2026-11-26), the forward pass
        // alone 2.6 s: 100 ms cancels during loading; 300 ms raced the start of the forward pass.
        assertThat(millis).isLessThan(2500L)
        assertThat(scanner.scan(listOf(photo), waFull, 6)).isInstanceOf(ScanOutcome.Detected::class.java)
    }

    @Test
    fun twoIdenticalPhotographsGiveTheShotsOfOne(): Unit = runBlocking {
        val photo = corpusPhoto()
        val one = scanner.scan(listOf(photo), waFull, 6) as ScanOutcome.Detected
        val started = SystemClock.elapsedRealtime()
        val two = scanner.scan(listOf(photo, photo), waFull, 6) as ScanOutcome.Detected
        Log.i(TAG, "scan of two identical photographs took ${SystemClock.elapsedRealtime() - started} ms")

        assertThat(two.viewsUsed).isEqualTo(2)
        assertThat(two.viewsTaken).isEqualTo(2)
        assertThat(two.result.failure).isNull()
        assertThat(two.result.shots).hasSize(one.result.shots.size)
        for (shot in one.result.shots) {
            val nearest = two.result.shots.minOf { hypot(it.x - shot.x, it.y - shot.y) }
            assertWithMessage("a shot near (${shot.x}, ${shot.y})").that(nearest).isAtMost(1e-4f)
        }
    }

    private companion object {
        const val TAG = "EndPhotoScanner"
        const val VIEW = "2026-08-15_bedeckt_frontal_02"
        const val CANCEL_AFTER_MS = 100L

        /** The same list as ScanReferenceRun.REFERENCE in :detection. */
        val REFERENCE: List<Pair<Double, Double>> = listOf(
            -0.0395 to -0.0838,
            -0.0097 to 0.0982,
            -0.0388 to 0.0128,
            -0.0958 to 0.0465
        )
    }
}
