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
import android.app.Activity
import android.app.Instrumentation
import android.provider.MediaStore
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.openActionBarOverflowOrOptionsMenu
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.VerificationModes.times
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import de.dreier.mytargets.R
import de.dreier.mytargets.app.ApplicationInstance
import de.dreier.mytargets.features.settings.SettingsManager
import de.dreier.mytargets.shared.models.Dimension
import de.dreier.mytargets.shared.models.Target
import de.dreier.mytargets.shared.models.db.End
import de.dreier.mytargets.shared.models.db.Round
import de.dreier.mytargets.shared.models.db.Shot
import de.dreier.mytargets.shared.targets.models.WAFull
import de.dreier.mytargets.shared.views.TargetViewBase
import de.dreier.mytargets.test.utils.rules.DbTestRuleBase
import de.dreier.mytargets.utils.PhotoAccess
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.Random

/**
 * The free camera mode (burst-scan design): the camera app is stubbed, the gallery is a
 * fake, the return from the camera is a pause and resume of the activity.
 */
@RunWith(AndroidJUnit4::class)
class BurstScanFlowTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val endDAO get() = ApplicationInstance.db.endDAO()
    private lateinit var round: Round

    @get:Rule
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule
    val db = object : DbTestRuleBase() {
        override fun addDatabaseContent() {
            val training = saveDefaultTraining(null, Random(8))
            round = Round(
                trainingId = training.id,
                index = 0,
                shotsPerEnd = 6,
                maxEndCount = 3,
                distance = Dimension(18f, Dimension.Unit.METER),
                target = Target(WAFull.ID, 0)
            )
            round.id = ApplicationInstance.db.roundDAO().insertRound(round)
        }
    }

    /**
     * A gallery of [count] copies of the corpus photo, taken just before the return;
     * [answers] says per query which ids are still being written (the rest are finished).
     */
    private inner class FakeGallery(count: Int, private val writing: List<Set<Long>> = listOf(emptySet())) : NewPhotos {
        val sources = (1..count).map { i ->
            File(context.cacheDir, "fake-gallery/$i.jpg").apply { parentFile!!.mkdirs(); corpusPhoto().copyTo(this, overwrite = true) }
        }
        val queries = AtomicInteger()
        val copied: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        var unreadable = emptySet<Long>()

        override suspend fun takenBetween(from: Long, to: Long): List<GalleryPhoto> {
            val pending = writing[minOf(queries.getAndIncrement(), writing.size - 1)]
            return sources.indices.map { i ->
                val id = i + 1L
                GalleryPhoto(id, to - (sources.size - i) * 10L, "IMG_$id.jpg", id in pending)
            }
        }

        override suspend fun copyTo(photo: GalleryPhoto, target: File): File? {
            if (photo.id in unreadable) return null
            copied += photo.id
            return sources[(photo.id - 1).toInt()].copyTo(target, overwrite = true)
        }
    }

    @Before
    fun setUp() {
        SettingsManager.inputMethod = TargetViewBase.EInputMethod.KEYBOARD
        SettingsManager.timerEnabled = false
        SettingsManager.scanPhotosDeclined = false
        ScanEnvironment.photoAccess = { PhotoAccess.FULL }
        Intents.init()
        intending(hasAction(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            .respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
    }

    @After
    fun tearDown() {
        Intents.release()
        ScanEnvironment.reset()
        File(context.cacheDir, "fake-gallery").deleteRecursively()
    }

    @Test
    fun twoPhotosAreEvaluatedWithoutADialog() {
        val gallery = use(FakeGallery(2))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            val end = waitFor(90_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(2)
            assertThat(endDAO.loadShots(end.id).count { it.scoringRing != Shot.NOTHING_SELECTED }).isGreaterThan(0)
            onView(withText(R.string.scan_another_photo)).check(doesNotExist())
            assertThat(gallery.copied).containsExactly(1L, 2L)
        }
    }

    @Test
    fun onePhotoIsEvaluated() {
        use(FakeGallery(1))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            val end = waitFor(60_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(1)
            // Model r6 finds four of the photo's five arrows: EndPhotoScannerDeviceTest.REFERENCE has four shots.
            assertThat(endDAO.loadShots(end.id).count { it.scoringRing != Shot.NOTHING_SELECTED }).isEqualTo(4)
        }
    }

    @Test
    fun eightPhotosEvaluateTheLastSix() {
        val gallery = use(FakeGallery(8))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            val end = waitFor(180_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(6)
            assertThat(gallery.copied).containsExactly(3L, 4L, 5L, 6L, 7L, 8L)
        }
    }

    @Test
    fun noPhotoEndsTheScan() {
        use(FakeGallery(0))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            waitFor(15_000) { textShown(scenario, R.string.scan_no_new_photo).takeIf { it } }
            val end = endDAO.loadEnds(round.id).single()
            assertThat(endDAO.loadEndImages(end.id)).isEmpty()
            assertThat(endDAO.loadShots(end.id).all { it.scoringRing == Shot.NOTHING_SELECTED }).isTrue()
        }
    }

    @Test
    fun anUncopyablePhotoIsLeftOut() {
        val gallery = use(FakeGallery(2)).apply { unreadable = setOf(1L) }
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            val end = waitFor(60_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(1)
            assertThat(gallery.copied).containsExactly(2L)
        }
    }

    @Test
    fun aLatePhotoIsEvaluated() {
        use(FakeGallery(2, writing = listOf(setOf(2L), emptySet())))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            val end = waitFor(90_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(2)
        }
    }

    @Test
    fun aRecreatedActivityCollectsOnce() {
        val gallery = use(FakeGallery(2))
        launch().use { scenario ->
            scanFromMenu()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            // Rotation or a process death while the camera is out: a new activity comes back.
            scenario.recreate()

            val end = waitFor(90_000) { scannedEnd() }
            assertThat(endDAO.loadEndImages(end.id)).hasSize(2)
            assertThat(gallery.copied).containsExactly(1L, 2L)
        }
    }

    @Test
    fun aDeclinedPermissionIsNotAskedAgain() {
        ScanEnvironment.photoAccess = { PhotoAccess.NONE }
        SettingsManager.scanPhotosDeclined = true
        intending(hasAction(MediaStore.ACTION_IMAGE_CAPTURE))
            .respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
        launch().use {
            scanFromMenu()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            intended(hasAction(MediaStore.ACTION_IMAGE_CAPTURE))
            intended(hasAction(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), times(0))
        }
    }

    @Test
    fun aDeclinedPhotoPermissionIsRememberedAndTheLoopRuns() {
        ScanEnvironment.photoAccess = { PhotoAccess.NONE }
        intending(hasAction(MediaStore.ACTION_IMAGE_CAPTURE))
            .respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
        launch().use {
            scanFromMenu()
            onView(withText(R.string.scan_photos_rationale)).check(androidx.test.espresso.assertion.ViewAssertions.matches(androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            onView(withText(android.R.string.ok)).perform(click())
            dismissSystemPermissionDialog()

            waitFor(10_000) { SettingsManager.scanPhotosDeclined.takeIf { it } }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            intended(hasAction(MediaStore.ACTION_IMAGE_CAPTURE))
            intended(hasAction(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), times(0))
        }
    }

    @Test
    fun aGrantedPhotoPermissionOpensTheFreeCamera() {
        var access = PhotoAccess.NONE
        ScanEnvironment.photoAccess = { access }
        use(FakeGallery(1))
        launch().use {
            scanFromMenu()
            onView(withText(android.R.string.ok)).perform(click())
            // What the system dialog would grant; the answer itself is read from photoAccess.
            access = PhotoAccess.FULL
            dismissSystemPermissionDialog()

            val end = waitFor(60_000) { scannedEnd() }
            intended(hasAction(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            assertThat(endDAO.loadEndImages(end.id)).hasSize(1)
            assertThat(SettingsManager.scanPhotosDeclined).isFalse()
        }
    }

    @Test
    fun galleryPhotosAreNeverDeleted() {
        val gallery = use(FakeGallery(2))
        launch().use { scenario ->
            scanFromMenu()
            backFromCamera(scenario)

            waitFor(90_000) { scannedEnd() }
            assertThat(gallery.sources.all { it.exists() }).isTrue()
            assertThat(scanCopies()).isEmpty()
        }
    }

    // --- helpers ---

    private fun <T : NewPhotos> use(gallery: T): T = gallery.also { g -> ScanEnvironment.newPhotos = { g } }

    private fun launch(): ActivityScenario<InputActivity> {
        val scenario = ActivityScenario.launch<InputActivity>(Intent(context, InputActivity::class.java).apply {
            putExtra(InputActivity.TRAINING_ID, round.trainingId)
            putExtra(InputActivity.ROUND_ID, round.id)
            putExtra(InputActivity.END_INDEX, 0)
        })
        waitFor(10_000) { var loaded = false; scenario.onActivity { loaded = it.data != null }; loaded.takeIf { it } }
        return scenario
    }

    private fun scanFromMenu() {
        openActionBarOverflowOrOptionsMenu(context)
        onView(withText(R.string.scan_end)).perform(click())
    }

    /**
     * The trip to the camera app. The stubbed answer already pauses and resumes the
     * activity on its delivery, as a real return does; nothing more to do than wait.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun backFromCamera(scenario: ActivityScenario<InputActivity>) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    /** Back on the system's permission question: its answer reaches the activity as "not granted". */
    private fun dismissSystemPermissionDialog() {
        SystemClock.sleep(1_500)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
    }

    private fun scanCopies(): List<File> = File(context.cacheDir, "scan").listFiles().orEmpty().toList()

    /** The end once the scan's shots are persisted and its copies are gone. */
    private fun scannedEnd(): End? {
        val end = endDAO.loadEnds(round.id).firstOrNull() ?: return null
        val entered = endDAO.loadShots(end.id).any { it.scoringRing != Shot.NOTHING_SELECTED }
        return end.takeIf { entered && scanCopies().isEmpty() }
    }

    private fun textShown(scenario: ActivityScenario<InputActivity>, text: Int): Boolean {
        var shown = false
        scenario.onActivity { activity ->
            val found = ArrayList<android.view.View>()
            activity.window.decorView.findViewsWithText(found, activity.getString(text), android.view.View.FIND_VIEWS_WITH_TEXT)
            shown = found.any { it.isShown }
        }
        return shown
    }

    private fun <T : Any> waitFor(timeoutMs: Long, probe: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            probe()?.let { return it }
            check(SystemClock.elapsedRealtime() < deadline) { "timed out after $timeoutMs ms" }
            SystemClock.sleep(200)
        }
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

    private companion object {
        const val VIEW = "2026-08-15_bedeckt_frontal_02"
    }
}
