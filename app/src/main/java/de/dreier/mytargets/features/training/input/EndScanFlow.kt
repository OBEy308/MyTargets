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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.afollestad.materialdialogs.MaterialDialog
import com.google.android.material.snackbar.Snackbar
import de.dreier.mytargets.R
import de.dreier.mytargets.app.ApplicationInstance
import de.dreier.mytargets.detection.SelectionReason
import de.dreier.mytargets.features.detection.EndPhotoScanner
import de.dreier.mytargets.features.detection.EndPhotoStore
import de.dreier.mytargets.features.detection.ScanApplication
import de.dreier.mytargets.features.detection.ScanMessage
import de.dreier.mytargets.features.detection.ScanSupport
import de.dreier.mytargets.shared.models.db.EndImage
import de.dreier.mytargets.shared.models.db.Shot
import de.dreier.mytargets.features.settings.SettingsManager
import de.dreier.mytargets.utils.PermissionUtils
import de.dreier.mytargets.utils.PhotoAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.aprilapps.easyphotopicker.DefaultCallback
import pl.aprilapps.easyphotopicker.EasyImage
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Scans the current end from one or more photographs (app integration 8b, multi-photo
 * scan): question, then the camera in a loop with the dialog "Photo N taken" after
 * each photograph, which is attached to the end at once; on "Auswerten" the scan
 * under a wake lock, entering and the message. The only state is the [PendingScan];
 * a dialog or run cut off by rotation or process death comes back from it, and
 * attaching is idempotent so that costs no second image.
 */
class EndScanFlow(private val activity: AppCompatActivity, private val host: Host) : DefaultLifecycleObserver {

    interface Host {
        /** The loaded training; null until the loader delivered it. */
        val loadedData: LoaderResult?

        /** Where the snackbars go. */
        val messageAnchor: View

        /** The snackbars sit above this view, so they do not cover it; null for the bottom edge. */
        val messageAnchorAbove: View?

        /** The ring for a position, as when the shot is plotted by hand. */
        fun zoneAt(x: Float, y: Float): Int

        /** Replaces the current end's shots and exact flag in view and database. */
        fun enterShots(shots: List<Shot>, exact: Boolean)

        /** The current end's images changed. */
        fun onImagesChanged()
    }

    /**
     * One run of attach, check, scan, enter for the scan [key];
     * [cancelledByUser] tells "Abbrechen" from the activity going away.
     */
    private class Run(val dialog: MaterialDialog, val key: String?) {
        lateinit var job: Job
        var cancelledByUser = false
    }

    /** What "Rückgängig" puts back, bound to its end. */
    private class Undo(val endId: Long, val shots: List<Shot>, val exact: Boolean)

    private enum class Action { UNDO, RETAKE }

    private val endDAO by lazy { ApplicationInstance.db.endDAO() }
    private var pending: PendingScan? = null
    private var current: Run? = null
    private var undo: Undo? = null
    /** The last message with an action (Undo or Retake); both belong to the end on screen. */
    private var actionBar: Snackbar? = null
    private val chooser = FaceChooser(activity)
    /** The face chooser is on screen for [pending]. */
    private var choosing = false
    /** The dialog "Photo N taken" is on screen for [pending]. */
    private var captureDialog: MaterialDialog? = null
    /** Photographs of [pending] are being attached; whoever started it shows what comes next. */
    private var attaching = false
    /**
     * This activity sent the camera intent and has had no answer yet. Lost with a process
     * death, rightly: the answer then comes before onResume and onLoadFinished.
     */
    private var cameraOpen = false
    /** The camera permission was asked for and not answered yet; the answer decides what comes next. */
    private var askingPermission = false
    /** The photo permission (or its explanation) is on screen; the answer decides the mode. */
    private var askingPhotos = false
    /** This activity opened the camera app in its free mode (burst-scan design 1); lost with a process death. */
    private var stillCameraOut = false
    /** ... and has left the screen since: the next resume is the return from the camera. */
    private var leftForCamera = false
    /** The photographs of a free scan are being fetched from the gallery. */
    private var collecting = false
    /**
     * Ends that got an image while the training was not loaded: the loader may have read
     * them before the insert, so [syncImages] reads them again once it is there.
     */
    private val staleImageEnds = mutableSetOf<Long>()
    /** The loaded training [syncImages] last looked at. */
    private var syncedData: LoaderResult? = null
    /** Per end, the number of the image read last given to the in-memory end, see [IMAGE_READS]. */
    private val imagesApplied = mutableMapOf<Long, Long>()

    fun restore(savedInstanceState: Bundle?) {
        pending = PendingScan.fromBundle(savedInstanceState?.getBundle(KEY_PENDING_SCAN))
    }

    fun save(outState: Bundle) {
        pending?.let { outState.putBundle(KEY_PENDING_SCAN, it.toBundle()) }
    }

    fun isOffered(data: LoaderResult): Boolean = ScanSupport.supports(data.currentRound.round.target)

    fun onMenuSelected() {
        val d = host.loadedData ?: return
        // A photograph is being attached; its dialog comes next. Or a free scan's photographs are being fetched.
        if (attaching || collecting) return
        val set = d.currentEnd.shots.count { it.scoringRing != Shot.NOTHING_SELECTED }
        if (set == 0) {
            requestCamera()
            return
        }
        // Asked before the camera, so no dialog has to survive a process death.
        MaterialDialog.Builder(activity)
            .content(activity.resources.getQuantityString(R.plurals.scan_replace_question, set, set))
            .positiveText(R.string.scan_replace)
            .negativeText(android.R.string.cancel)
            .onPositive { _, _ -> requestCamera() }
            .show()
    }

    fun onCameraPermissionResult(granted: Boolean) {
        askingPermission = false
        when (afterPermission(pending, granted)) {
            PermissionStep.START_SCAN -> chooseMode()
            PermissionStep.OPEN_CAMERA -> openCamera()
            PermissionStep.CAPTURE_DIALOG -> showCaptureDialog()
            PermissionStep.NOTHING -> Unit
        }
    }

    /** A new scan (menu, Retake), asking for the camera permission first if needed. */
    private fun requestCamera() {
        // Without the runtime permission the capture intent throws a SecurityException.
        if (PermissionUtils.hasCameraPermission(activity)) {
            chooseMode()
        } else {
            askPermission()
        }
    }

    private fun askPermission() {
        askingPermission = true
        PermissionUtils.requestCameraPermission(activity)
    }

    /** A new scan: the free camera mode if the gallery may be read, else the loop (burst-scan design 7, 8). */
    private fun chooseMode() {
        val access = ScanEnvironment.photoAccess(activity)
        val stillCamera = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).resolveActivity(activity.packageManager) != null
        when (scanMode(stillCamera, access, SettingsManager.scanPhotosDeclined)) {
            ScanMode.FREE -> startFree()
            ScanMode.ASK_PHOTOS -> askPhotos()
            ScanMode.LOOP -> {
                if (access == PhotoAccess.PARTIAL && !partialHintShown) {
                    partialHintShown = true
                    snackbar(activity.getString(R.string.scan_partial_photo_access)).show()
                }
                startScan()
            }
        }
    }

    /** Once: why the app wants the photos, then the system question. */
    private fun askPhotos() {
        askingPhotos = true
        MaterialDialog.Builder(activity)
            .content(R.string.scan_photos_rationale)
            .positiveText(android.R.string.ok)
            .cancelable(false)
            .onPositive { _, _ -> PermissionUtils.requestPhotos(activity) }
            .show()
    }

    /** The answer to the photo permission; partial access counts as declined. Declined is never asked again. */
    fun onPhotosPermissionResult() {
        askingPhotos = false
        if (ScanEnvironment.photoAccess(activity) == PhotoAccess.FULL) {
            startFree()
        } else {
            SettingsManager.scanPhotosDeclined = true
            startScan()
        }
    }

    /** Opens the camera app in its free mode; the photographs come from the gallery on the return. */
    private fun startFree() {
        val d = host.loadedData ?: return
        pending = PendingScan(endId = d.currentEnd.end.id, photos = emptyList(), capturing = true, startedAt = System.currentTimeMillis())
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), REQUEST_STILL_CAMERA)
            stillCameraOut = true
            leftForCamera = false
        } catch (e: ActivityNotFoundException) {
            // Gone between the check and the intent: the loop, as without the permission.
            pending = pending?.copy(startedAt = null)
            openCamera()
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        if (stillCameraOut) leftForCamera = true
    }

    /**
     * Back from the camera app: the photographs taken since it opened, copied out of the
     * gallery (which is never changed), then the run as after "Auswerten".
     */
    private fun collect(p: PendingScan) {
        val startedAt = p.startedAt ?: return
        collecting = true
        stillCameraOut = false
        leftForCamera = false
        val returnedAt = System.currentTimeMillis()
        val gallery = ScanEnvironment.newPhotos(activity)
        activity.lifecycleScope.launch {
            try {
                val chosen = awaitScanPhotos(gallery, startedAt, returnedAt, System::currentTimeMillis) { delay(it) }
                val copies = chosen.photos.mapNotNull { gallery.copyTo(it, File(File(activity.cacheDir, SCAN_DIR), scanCopyName(startedAt, it.id))) }
                if (pending != p) {
                    // Another scan meanwhile: these copies are nobody's.
                    copies.forEach { it.delete() }
                    return@launch
                }
                if (copies.isEmpty()) {
                    pending = null
                    snackbar(activity.getString(R.string.scan_no_new_photo)).show()
                    return@launch
                }
                if (chosen.taken > chosen.photos.size) {
                    Toast.makeText(activity, activity.getString(R.string.scan_last_photos, chosen.photos.size, chosen.taken), Toast.LENGTH_LONG).show()
                }
                pending = p.copy(photos = copies.map { PendingPhoto(it.path, null) }, capturing = false)
            } finally {
                collecting = false
            }
            if (isActive) resume()
        }
    }

    /** A new scan of the end on screen, with no photograph yet. */
    private fun startScan() {
        val d = host.loadedData ?: return
        // Fixed before the camera opens: after a process death the end would be unknown.
        pending = PendingScan(endId = d.currentEnd.end.id, photos = emptyList(), capturing = true)
        openCamera()
    }

    /** Opens the camera for the next photograph of [pending]; the scan itself stays. */
    private fun openCamera() {
        // A dialog left from before a rotation must not be answered while the camera is out.
        captureDialog?.dismiss()
        captureDialog = null
        try {
            EasyImage.openCameraForImage(activity, 0)
            cameraOpen = true
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.no_camera_app, Toast.LENGTH_LONG).show()
            backFromCamera()
        } catch (e: SecurityException) {
            // The permission went between the check and the intent.
            Timber.w(e, "The camera may not be used")
            backFromCamera()
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // The free camera's answer says nothing; the return is the next resume (burst-scan design 1).
        if (requestCode == REQUEST_STILL_CAMERA) {
            Timber.d("Free camera answered %d", resultCode)
            return
        }
        EasyImage.handleActivityResult(requestCode, resultCode, data, activity, object : DefaultCallback() {
            override fun onImagesPicked(imageFiles: List<File>, source: EasyImage.ImageSource, type: Int) {
                cameraOpen = false
                val photo = imageFiles.firstOrNull() ?: return backFromCamera()
                onPhoto(photo)
            }

            override fun onCanceled(source: EasyImage.ImageSource?, type: Int) {
                cameraOpen = false
                if (source == EasyImage.ImageSource.CAMERA_IMAGE) {
                    val left = EasyImage.lastlyTakenButCanceledPhoto(activity.applicationContext)
                    // Never one of this scan's photographs, should the library still name it.
                    if (left != null && pending?.photos?.none { it.originalPath == left.path } != false) left.delete()
                }
                backFromCamera()
            }

            override fun onImagePickerError(e: Exception, source: EasyImage.ImageSource?, type: Int) {
                cameraOpen = false
                Timber.e(e, "The camera returned no usable picture")
                show(ScanMessage.PhotoUnreadable)
                backFromCamera()
            }
        })
    }

    /** The camera gave no photograph: the dialog again for the ones there are, else the scan ends as before. */
    private fun backFromCamera() {
        val p = pending ?: return
        if (!p.capturing) return
        if (p.photos.isEmpty()) pending = null else showCaptureDialog()
    }

    /** A photograph came back: append it, attach it at once (design decision 3), then the dialog. */
    private fun onPhoto(photo: File) {
        val p = pending
        if (p != null && p.photos.any { it.originalPath == photo.path }) {
            // The same result a second time: the photograph is there already.
            showCaptureDialog()
            return
        }
        if (p == null || !p.capturing || p.full) {
            // No scan to put it on.
            Timber.w("A photograph came back without a scan taking one, dropping it")
            photo.delete()
            return
        }
        val next = p.withPhoto(photo.path)
        pending = next
        attaching = true
        activity.lifecycleScope.launch {
            try {
                val name = attach(photo, next.endId)
                if (name != null) pending?.takeIf { it.key == next.key }?.let { pending = it.withStored(photo.path, name) }
            } finally {
                attaching = false
            }
            // Gone with the activity: the saved pending scan brings the dialog back.
            // resume(), not the dialog alone: "Auswerten" may have been chosen meanwhile.
            if (isActive) resume()
        }
    }

    /** The dialog "Photo N taken" for [pending]; it only shows the state, so it can come back any time. */
    private fun showCaptureDialog() {
        val p = pending ?: return
        if (resumeStep(p) != ResumeStep.CAPTURE_DIALOG || captureDialog != null || attaching || cameraOpen || askingPermission) return
        val key = p.key
        val builder = MaterialDialog.Builder(activity)
            .title(activity.getString(R.string.scan_photo_taken, p.photos.size))
            .cancelable(false)
            .positiveText(R.string.scan_evaluate)
            .onPositive { _, _ ->
                captureDialog = null
                evaluate(key)
            }
            .negativeText(R.string.scan_discard)
            .onNegative { _, _ ->
                captureDialog = null
                discard(key)
            }
        if (offersAnotherPhoto(p)) {
            builder.neutralText(R.string.scan_another_photo)
                .onNeutral { _, _ ->
                    captureDialog = null
                    anotherPhoto(key)
                }
        }
        captureDialog = builder.show()
    }

    private fun capturingScan(key: String?): PendingScan? = pending?.takeIf { it.key == key && it.capturing }

    private fun anotherPhoto(key: String?) {
        val p = capturingScan(key) ?: return
        when {
            !offersAnotherPhoto(p) -> showCaptureDialog()
            // The permission may have gone since the first photograph (e.g. revoked, process restarted).
            PermissionUtils.hasCameraPermission(activity) -> openCamera()
            // The answer continues this scan, see afterPermission.
            else -> askPermission()
        }
    }

    private fun evaluate(key: String?) {
        val p = capturingScan(key) ?: return
        pending = p.copy(capturing = false)
        resume()
    }

    /** Ends the scan without evaluating; the photographs stay on the end, only the originals go. */
    private fun discard(key: String?) {
        val p = capturingScan(key) ?: return
        attaching = true
        activity.lifecycleScope.launch {
            // Normally all attached already; not after a process death between photograph and attach.
            val stored = try {
                attachMissing(p)
            } finally {
                attaching = false
            }
            // Gone with the activity: the saved pending scan asks again; keep the originals until then.
            if (!isActive) return@launch
            stored.photos.forEach { File(it.originalPath).delete() }
            if (pending?.key == key) pending = null
            val count = stored.photos.count { it.storedImageName != null }
            snackbar(activity.resources.getQuantityString(R.plurals.scan_discarded, count, count)).show()
        }
    }

    /**
     * Brings back what [pending] stands for once the training is loaded: the dialog
     * "Photo N taken" (rotation, process death), the face chooser, or the run after
     * "Auswerten". Called at the end of onLoadFinished and from onResume. Does
     * nothing while a run, a dialog, an attach or the camera is going.
     */
    fun resume() {
        syncImages()
        val saved = pending ?: return
        if (current != null || choosing || attaching || cameraOpen || askingPermission || captureDialog != null) return
        if (collecting || askingPhotos) return
        if (host.loadedData == null) return
        if (resumeStep(saved) == ResumeStep.COLLECT_PHOTOS) {
            // Still on screen after opening the camera app: it has not come up yet.
            if (stillCameraOut && !leftForCamera) return
            collect(saved)
            return
        }
        // The camera is open or about to open (the permission answer comes before onResume).
        if (resumeStep(saved) == ResumeStep.WAIT_FOR_CAMERA) return
        val p = saved.keepingPresent { File(it).exists() }
        if (p == null) {
            // A run finished after this state was saved (e.g. home during the scan, then process death).
            Timber.i("Pending scan of end ${saved.endId} has no photo any more, dropping it")
            pending = null
            return
        }
        if (p != saved) {
            Timber.w("Pending scan of end ${p.endId}: ${saved.photos.size - p.photos.size} originals gone, going on without")
            pending = p
        }
        when (resumeStep(p)) {
            ResumeStep.WAIT_FOR_CAMERA -> Unit
            // Taken care of above.
            ResumeStep.COLLECT_PHOTOS -> Unit
            ResumeStep.CAPTURE_DIALOG -> showCaptureDialog()
            // The face choice was open when the activity went away: ask again, no new scan.
            ResumeStep.CHOOSE_FACE -> chooseFace(p)
            ResumeStep.EVALUATE -> startRun(p)
        }
    }

    private fun startRun(p: PendingScan) {
        val text = if (p.photos.size > 1) {
            activity.getString(R.string.scan_progress_views, p.photos.size)
        } else {
            activity.getString(R.string.scan_progress)
        }
        val dialog = MaterialDialog.Builder(activity)
            .content(text)
            .progress(true, 0)
            .cancelable(false)
            .negativeText(android.R.string.cancel)
            .onNegative { _, _ -> cancelByUser() }
            .show()
        val run = Run(dialog, p.key)
        current = run
        run.job = activity.lifecycleScope.launch { execute(p, run) }
    }

    /** The end on screen changes: the scan's Undo no longer applies. */
    fun onEndChanged() {
        actionBar?.dismiss()
        actionBar = null
        undo = null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        // The job dies with the activity; its dialog must not leak the window.
        current?.dialog?.dismiss()
        // Without an answer: the pending scan brings the dialog or the choice back.
        captureDialog?.dismiss()
        captureDialog = null
        chooser.dismiss()
        choosing = false
    }

    private fun cancelByUser() {
        val run = current ?: return
        run.cancelledByUser = true
        run.job.cancel()
        // At once, not in the run's finally: a resume() before that must not start this scan again.
        if (pending?.key == run.key) pending = null
        // A new scan may start at once; this run cleans up when its current step returns.
        current = null
    }

    private suspend fun execute(start: PendingScan, run: Run) {
        // The screen may go off in the pocket; the run goes on (design decision 4).
        val wakeLock = (activity.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        val originals = start.photos.map { File(it.originalPath) }
        var done = false
        var choice: PendingScan? = null
        try {
            // Every photograph hangs on the end before anything else, even if cancelled meanwhile.
            val p = attachMissing(start)
            currentCoroutineContext().ensureActive()
            val attached = p.photos.all { it.storedImageName != null }
            val d = host.loadedData
            if (d == null || d.currentEnd.end.id != p.endId) {
                showOtherEnd(d, p.endId, attached, p.photos.size)
                done = true
                return
            }
            val round = d.currentRound.round
            val outcome = EndPhotoScanner.get(activity)
                .scan(originals, round.target, round.shotsPerEnd, p.faceHint, hintIndex = p.hintIndex)
            // The end on screen may have changed while the scan ran.
            val now = host.loadedData
            if (now == null || now.currentEnd.end.id != p.endId) {
                showOtherEnd(now, p.endId, attached, p.photos.size)
                done = true
                return
            }
            val report = ScanApplication.apply(outcome, now.currentEnd.shots, host::zoneAt)
            val message = afterScan(report.message, hinted = p.faceHint != null)
            if (message is ScanMessage.ChooseFace) {
                // Not done: the originals stay for the second scan (face-choice design).
                val open = p.copy(
                    candidates = message.candidates,
                    faceHint = null,
                    hintIndex = message.view.coerceIn(p.photos.indices)
                )
                if (pending?.key == p.key) {
                    pending = open
                    choice = open
                }
                return
            }
            report.shots?.let { enter(it, p.endId) }
            show(message, round.target.name)
            done = true
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            if (done || run.cancelledByUser) {
                // Only now: attachMissing ran to its end before anything could set either.
                originals.forEach { it.delete() }
                if (pending?.key == start.key) pending = null
            }
            // Otherwise the activity is going away: the saved pending scan starts the run again.
            run.dialog.dismiss()
            if (current === run) current = null
            val open = choice
            if (open != null && !run.cancelledByUser && pending === open) chooseFace(open)
        }
    }

    /**
     * Shows the face chooser for the photograph `hintIndex` of [p]; a tap scans again with
     * that hint on that photograph, Abbrechen ends like a mismatch.
     */
    private fun chooseFace(p: PendingScan) {
        val candidates = p.candidates ?: return
        if (p.photos.isEmpty()) return
        val view = (p.hintIndex ?: 0).coerceIn(p.photos.indices)
        choosing = true
        chooser.show(
            File(p.photos[view].originalPath), candidates,
            onChosen = { tap ->
                choosing = false
                val now = pending
                if (now != null && now.key == p.key) {
                    pending = now.copy(candidates = null, faceHint = tap, hintIndex = view)
                    resume()
                }
            },
            onCancel = {
                choosing = false
                if (pending?.key == p.key) pending = null
                p.photos.forEach { File(it.originalPath).delete() }
                show(ScanMessage.FaceMismatch, host.loadedData?.currentRound?.round?.target?.name ?: "")
            }
        )
    }

    /**
     * Attaches every photograph of [p] that does not hang on the end yet and notes the
     * names in [pending]. Runs to its end even when the caller is cancelled meanwhile,
     * so the originals may go afterwards.
     * @return [p] with the names of the photographs now attached
     */
    private suspend fun attachMissing(p: PendingScan): PendingScan = withContext(NonCancellable) {
        var q = p
        for (photo in p.photos) {
            if (photo.storedImageName != null) continue
            val name = attach(File(photo.originalPath), p.endId) ?: continue
            q = q.withStored(photo.originalPath, name)
            pending?.takeIf { it.key == p.key }?.let { pending = it.withStored(photo.originalPath, name) }
        }
        q
    }

    /**
     * Puts the 2048 px copy on the end, at most once per photo: the name is fixed
     * per original and the database is asked first, under one lock for the
     * whole process, because a run cut off by rotation may still be writing.
     * @return the file name, or null if attaching failed (logged; the scan goes on)
     */
    private suspend fun attach(original: File, endId: Long): String? {
        val name = EndPhotoStore.nameFor(original)
        // Not cancellable: after a cancel the row is written anyway, and an in-memory end that
        // does not know it would drop it with the next gallery edit (replaceImages). On the same
        // dispatcher this returns normally even for a cancelled job; callers check right after.
        val attached = withContext(NonCancellable) {
            val images = withContext(Dispatchers.IO) {
                STORE_LOCK.withLock {
                    val file = File(activity.filesDir, name)
                    try {
                        if (endDAO.countEndImages(endId, name) == 0) {
                            try {
                                EndPhotoStore.store(original, activity.filesDir)
                                endDAO.insertEndImage(EndImage(fileName = name, endId = endId))
                            } catch (e: Throwable) {
                                // Written but not attached (e.g. the end was deleted): nothing refers to it.
                                file.delete()
                                throw e
                            }
                        }
                        IMAGE_READS.incrementAndGet() to endDAO.loadEndImages(endId)
                    } catch (e: Exception) {
                        Timber.e(e, "Could not attach the scan photo to end $endId")
                        null
                    } catch (e: OutOfMemoryError) {
                        Timber.e(e, "Out of memory attaching the scan photo to end $endId")
                        null
                    }
                }
            } ?: return@withContext false
            refreshImages(endId, images.second, images.first)
            true
        }
        return if (attached) name else null
    }

    /**
     * Gives the in-memory end [endId], wherever it is in the training, the images from the
     * database: the gallery writes this list back as the truth.
     */
    private fun refreshImages(endId: Long, images: List<EndImage>, read: Long) {
        val d = host.loadedData
        if (d == null) {
            staleImageEnds += endId
            return
        }
        // Two reads may come back out of order; the later one knows every image of the earlier.
        if (read <= (imagesApplied[endId] ?: 0L)) return
        imagesApplied[endId] = read
        val end = d.training.rounds.flatMap { it.ends }.firstOrNull { it.end.id == endId } ?: return
        end.images = images.toMutableList()
        if (d.currentEnd.end.id == endId) host.onImagesChanged()
    }

    /**
     * Makes sure the in-memory ends know every image attached here, once the training is
     * loaded: the ends attached to before it was there, and the pending scan's end whenever
     * a new load arrives (it may have been read before an insert, e.g. right after a
     * process death). Otherwise a gallery edit would write the stale list back and drop
     * the image.
     */
    private fun syncImages() {
        val d = host.loadedData ?: return
        val ends = staleImageEnds.toMutableSet()
        staleImageEnds.clear()
        if (d !== syncedData) {
            syncedData = d
            pending?.takeIf { p -> p.photos.any { it.storedImageName != null } }?.let { ends += it.endId }
        }
        if (ends.isEmpty()) return
        activity.lifecycleScope.launch {
            for (endId in ends) {
                val read = withContext(Dispatchers.IO) {
                    STORE_LOCK.withLock {
                        try {
                            IMAGE_READS.incrementAndGet() to endDAO.loadEndImages(endId)
                        } catch (e: Exception) {
                            Timber.e(e, "Could not read the images of end $endId")
                            null
                        }
                    }
                } ?: continue
                refreshImages(endId, read.second, read.first)
            }
        }
    }

    private fun enter(shots: List<Shot>, endId: Long) {
        val d = host.loadedData ?: return
        undo = Undo(endId, d.currentEnd.shots.map { it.copy() }, d.currentEnd.end.exact)
        host.enterShots(shots, exact = true)
    }

    private fun undoScan() {
        val u = undo ?: return
        undo = null
        val d = host.loadedData ?: return
        // Never write the old shots into another end.
        if (d.currentEnd.end.id != u.endId) return
        host.enterShots(u.shots, u.exact)
    }

    private fun showOtherEnd(data: LoaderResult?, endId: Long, attached: Boolean, photos: Int) {
        val number = data?.training?.rounds
            ?.flatMap { it.ends }
            ?.firstOrNull { it.end.id == endId }
            ?.end?.index?.plus(1)
        val text = when {
            number == null -> activity.getString(R.string.scan_end_gone)
            attached -> activity.resources.getQuantityString(R.plurals.scan_other_end, photos, number, photos)
            else -> activity.getString(R.string.scan_other_end_not_attached, number)
        }
        snackbar(text).show()
    }

    /** "N arrows detected", with the photographs used when more than one was taken. */
    private fun completeText(found: Int, views: ScanMessage.Views?): String {
        val res = activity.resources
        return when {
            views == null -> res.getQuantityString(R.plurals.scan_complete, found, found)
            views.used < views.taken ->
                res.getQuantityString(R.plurals.scan_complete_views_partial, found, found, views.used, views.taken)
            else -> res.getQuantityString(R.plurals.scan_complete_views, found, found, views.taken)
        }
    }

    /** Appends "(from N photos)" when more than one photograph was taken. */
    private fun withViews(text: String, views: ScanMessage.Views?): String = when {
        views == null -> text
        views.used < views.taken -> text + " " + activity.getString(R.string.scan_views_suffix_partial, views.used, views.taken)
        else -> text + " " + activity.getString(R.string.scan_views_suffix, views.taken)
    }

    private fun show(message: ScanMessage, targetName: String = "") {
        val (text, action) = when (message) {
            is ScanMessage.Complete -> completeText(message.found, message.views) to Action.UNDO
            is ScanMessage.Fewer ->
                withViews(activity.getString(R.string.scan_fewer, message.found, message.expected), message.views) to Action.UNDO
            is ScanMessage.Uncertain -> withViews(
                activity.getString(
                    if (message.reason == SelectionReason.SPOT_OVERFLOW) R.string.scan_spot_overflow else R.string.scan_ambiguous,
                    message.sure
                ),
                message.views
            ) to Action.UNDO
            ScanMessage.NoArrows -> activity.getString(R.string.scan_no_arrows) to Action.RETAKE
            ScanMessage.FaceNotFound -> activity.getString(R.string.scan_face_not_found) to Action.RETAKE
            ScanMessage.FaceMismatch -> activity.getString(R.string.scan_face_mismatch, targetName) to null
            // Handled by the face chooser in execute, never shown as a message.
            is ScanMessage.ChooseFace -> return
            ScanMessage.PhotoUnreadable -> activity.getString(R.string.scan_photo_unreadable) to null
            is ScanMessage.Failed -> {
                Timber.e(message.cause, "The scan failed")
                activity.getString(R.string.scan_failed) to null
            }
            ScanMessage.Unsupported -> {
                Timber.w("A scan ran for a face that is not supported")
                return
            }
        }
        val bar = snackbar(text)
        when (action) {
            Action.UNDO -> {
                bar.setAction(R.string.undo) { undoScan() }
                bar.duration = ACTION_DURATION_MS
                actionBar = bar
            }
            // Nothing was entered, so no question again; an earlier "replace" still stands.
            // A new scan with an empty list.
            Action.RETAKE -> {
                bar.setAction(R.string.scan_retake) { requestCamera() }
                bar.duration = ACTION_DURATION_MS
                actionBar = bar
            }
            null -> Unit
        }
        bar.show()
    }

    /** Above the button bar: an action message stays for seconds and must not cover Prev and Next. */
    private fun snackbar(text: String): Snackbar =
        Snackbar.make(host.messageAnchor, text, Snackbar.LENGTH_LONG).apply { anchorView = host.messageAnchorAbove }

    private companion object {
        const val KEY_PENDING_SCAN = "pending_scan"

        /** startActivityForResult code of the free camera; not EasyImage's nor the gallery's. */
        const val REQUEST_STILL_CAMERA = 4711

        /** Where the copies of a free scan's photographs live until the run is done. */
        const val SCAN_DIR = "scan"

        /** The hint on partial photo access, once per process. */
        @Volatile
        var partialHintShown = false

        /**
         * A message with an action stays long enough to act on it; LENGTH_LONG is
         * under three seconds. Not indefinite: the bar covers the buttons below.
         */
        const val ACTION_DURATION_MS = 8_000

        const val WAKE_LOCK_TAG = "MyTargets:scan"

        /**
         * Enough for six photographs and loading the model (about 2.7 s per photograph
         * on the S25), and finite: after it Android lets the phone sleep, the run goes
         * on when it wakes (design decision 4).
         */
        const val WAKE_LOCK_TIMEOUT_MS = 60_000L

        /** One attach at a time in the whole process, see [attach]. */
        val STORE_LOCK = Mutex()

        /** Numbers the image reads made under [STORE_LOCK], so a later read always wins. */
        val IMAGE_READS = AtomicLong()
    }
}

/** What the free camera mode reads; tests replace it. */
internal object ScanEnvironment {
    var newPhotos: (Context) -> NewPhotos = { MediaStoreNewPhotos(it) }
    var photoAccess: (Context) -> PhotoAccess = { PermissionUtils.photoAccess(it) }

    fun reset() {
        newPhotos = { MediaStoreNewPhotos(it) }
        photoAccess = { PermissionUtils.photoAccess(it) }
    }
}

/** What [EndScanFlow.resume] brings back for a pending scan. */
internal enum class ResumeStep {
    /** Back from the camera app in its free mode: the new photographs are fetched from the gallery. */
    COLLECT_PHOTOS,

    /** No photograph yet: the camera is open or about to open. */
    WAIT_FOR_CAMERA,

    /** Photographs are being taken: the dialog "Photo N taken". */
    CAPTURE_DIALOG,

    /** The face choice was open. */
    CHOOSE_FACE,

    /** "Auswerten" was chosen: the run. */
    EVALUATE
}

internal fun resumeStep(p: PendingScan): ResumeStep = when {
    p.capturing && p.startedAt != null && p.photos.isEmpty() -> ResumeStep.COLLECT_PHOTOS
    p.photos.isEmpty() -> ResumeStep.WAIT_FOR_CAMERA
    p.capturing -> ResumeStep.CAPTURE_DIALOG
    p.candidates != null -> ResumeStep.CHOOSE_FACE
    else -> ResumeStep.EVALUATE
}

/**
 * The message a scan run shows. After a face tap ([hinted]) no second choice opens:
 * if nothing registers again, today's mismatch message counts (design decision 7).
 */
internal fun afterScan(message: ScanMessage, hinted: Boolean): ScanMessage =
    if (hinted && message is ScanMessage.ChooseFace) ScanMessage.FaceMismatch else message

/** How a new scan takes its photographs (burst-scan design, decisions 7 and 8). */
internal enum class ScanMode {
    /** The camera app in its free mode, the photographs from the gallery afterwards. */
    FREE,

    /** Ask for the photo permission first; the answer decides between FREE and LOOP. */
    ASK_PHOTOS,

    /** One camera trip per photograph with the dialog, as in the multi-photo scan. */
    LOOP
}

/** Partial access hides new photographs, so it counts like none; a declined permission is not asked again. */
internal fun scanMode(stillCameraAvailable: Boolean, access: PhotoAccess, declined: Boolean): ScanMode = when {
    !stillCameraAvailable -> ScanMode.LOOP
    access == PhotoAccess.FULL -> ScanMode.FREE
    access == PhotoAccess.PARTIAL || declined -> ScanMode.LOOP
    else -> ScanMode.ASK_PHOTOS
}

/** What the answer to the camera permission leads to. */
internal enum class PermissionStep {
    /** A new scan: asked from the menu or Retake. */
    START_SCAN,

    /** "Another photo" of the scan with photographs, granted. */
    OPEN_CAMERA,

    /** "Another photo" denied (or no more allowed): back to the dialog, the photographs stay. */
    CAPTURE_DIALOG,

    /** Denied for a new scan: nothing, as before. */
    NOTHING
}

/**
 * A scan still taking photographs with some already there asked for "Another photo";
 * anything else asked for a new scan.
 */
internal fun afterPermission(p: PendingScan?, granted: Boolean): PermissionStep {
    val continuing = p != null && p.capturing && p.photos.isNotEmpty()
    return when {
        continuing && granted && offersAnotherPhoto(p!!) -> PermissionStep.OPEN_CAMERA
        continuing -> PermissionStep.CAPTURE_DIALOG
        granted -> PermissionStep.START_SCAN
        else -> PermissionStep.NOTHING
    }
}

/** The dialog "Photo N taken" offers "Another photo" below the limit only (design decision 1). */
internal fun offersAnotherPhoto(p: PendingScan): Boolean = !p.full

/** Tells one scan from the next: its first photograph's file; null while the camera is open for it. */
private val PendingScan.key: String? get() = photos.firstOrNull()?.originalPath
