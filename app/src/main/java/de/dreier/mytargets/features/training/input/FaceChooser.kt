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

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.afollestad.materialdialogs.MaterialDialog
import de.dreier.mytargets.R
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.FaceCandidate
import de.dreier.mytargets.features.detection.EndPhotoStore
import de.dreier.mytargets.features.detection.FaceChooserView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * "Mehrere Auflagen im Bild – tippe die gemeinte an." (face-choice design).
 * One tap on the photo chooses; Abbrechen cancels. Going away with the
 * activity ([dismiss]) calls neither: the pending scan brings the choice back.
 */
class FaceChooser(private val activity: AppCompatActivity) {

    private var dialog: MaterialDialog? = null
    private var loading: Job? = null

    /** A long edge of about 1024 px is plenty for a dialog. */
    private val longEdge = 1024

    fun show(photo: File, candidates: List<FaceCandidate>, onChosen: (Vec2) -> Unit, onCancel: () -> Unit) {
        dismiss()
        loading = activity.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    EndPhotoStore.upright(photo, longEdge)
                } catch (e: IOException) {
                    Timber.e(e, "Could not show the photo to choose the face")
                    null
                } catch (e: OutOfMemoryError) {
                    Timber.e(e, "Out of memory showing the photo to choose the face")
                    null
                }
            }
            if (bitmap == null) {
                onCancel()
                return@launch
            }
            var answered = false
            val view = FaceChooserView(activity, bitmap, candidates) { tap ->
                if (answered) return@FaceChooserView
                answered = true
                dialog?.dismiss()
                dialog = null
                onChosen(tap)
            }
            dialog = MaterialDialog.Builder(activity)
                .title(R.string.scan_choose_face)
                .customView(view, false)
                .cancelable(false)
                .negativeText(android.R.string.cancel)
                .onNegative { _, _ ->
                    if (!answered) {
                        answered = true
                        dialog = null
                        onCancel()
                    }
                }
                .show()
        }
    }

    /** Closes the dialog without an answer, e.g. when the activity goes away. */
    fun dismiss() {
        loading?.cancel()
        loading = null
        dialog?.dismiss()
        dialog = null
    }
}
