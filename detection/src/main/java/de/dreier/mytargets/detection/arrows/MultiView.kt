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

package de.dreier.mytargets.detection.arrows

import de.dreier.mytargets.detection.DetectionResult
import de.dreier.mytargets.detection.geometry.CameraIntrinsics
import de.dreier.mytargets.detection.geometry.Vec2
import de.dreier.mytargets.detection.registration.RegistrationOutcome
import org.opencv.core.Mat

/** One photograph, decoded: 8-bit BGR after its EXIF turn. The detector releases [image] once it is done with it. */
class DecodedView(val image: Mat, val intrinsics: CameraIntrinsics)

/**
 * One photograph of an end, opened only when its turn comes so that never
 * more than one full photograph is in memory (multi-photo design,
 * Schnittstelle). [open] returns null when the photograph cannot be read.
 * [faceHint] is the face the user tapped on this photograph, if any.
 */
class ViewInput(val faceHint: Vec2? = null, val open: () -> DecodedView?)

/** What became of one view. */
sealed interface ViewOutcome {
    data object Unreadable : ViewOutcome

    class NotRegistered(val registration: RegistrationOutcome.Failed) : ViewOutcome

    /** [imageWidth] and [imageHeight] are the decoded photograph's, which the registration maps from. */
    class Registered(
        val registration: RegistrationOutcome.Registered,
        val imageWidth: Int,
        val imageHeight: Int
    ) : ViewOutcome
}

/**
 * [views] in the order they were given. [analysed] works on the mean heatmap
 * of the registered views and carries the registration of the first of them;
 * null when none registered. Its timings are sums over the views.
 */
class MultiViewAnalysis(val views: List<ViewOutcome>, val analysed: LearnedAnalysis.Analysed?)

/**
 * [viewsUsed] registered photographs out of [viewsTaken]. When none
 * registered, [failedView] is the index of the view whose failure [result]
 * reports (null when none could be read at all, then [allUnreadable]).
 */
class MultiViewResult(
    val result: DetectionResult,
    val viewsUsed: Int,
    val viewsTaken: Int,
    val failedView: Int?,
    val allUnreadable: Boolean
)
