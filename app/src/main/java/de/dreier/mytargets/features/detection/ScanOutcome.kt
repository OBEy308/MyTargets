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

import de.dreier.mytargets.detection.DetectionResult
import de.dreier.mytargets.detection.arrows.MultiViewResult

/**
 * What a scan came to (app integration 8a). Each case gets its own answer in
 * 8b (arrow design, Fehlerfälle); a face that was not found or does not match
 * is a Detected with result.failure set. Data classes, so a log line or a
 * failed assertion shows the case and its cause.
 */
sealed class ScanOutcome {
    /**
     * [viewsUsed] registered photographs out of [viewsTaken]; when none
     * registered, [failedView] is the photograph whose failure [result] reports.
     */
    data class Detected(
        val result: DetectionResult,
        val modelName: String,
        val viewsUsed: Int = 1,
        val viewsTaken: Int = 1,
        val failedView: Int? = null
    ) : ScanOutcome()

    /** The face is not a WA full face; 8b does not offer the scan for it. */
    data object Unsupported : ScanOutcome()

    /** The file is missing, empty, cut off or in a format imread cannot decode; with several, all of them. */
    data class PhotoUnreadable(val cause: Throwable) : ScanOutcome()

    /** OpenCV or the network did not load; the next scan tries again. */
    data class ModelUnavailable(val cause: Throwable) : ScanOutcome()

    /** The detection itself broke off, e.g. out of memory in the forward pass. */
    data class ScanFailed(val cause: Throwable) : ScanOutcome()
}

internal object ScanOutcomes {

    /** The outcome of a detection over several photographs; none readable is PhotoUnreadable. */
    fun of(result: MultiViewResult, modelName: String): ScanOutcome =
        if (result.allUnreadable) {
            ScanOutcome.PhotoUnreadable(PhotoUnreadableException("all ${result.viewsTaken} photos unreadable"))
        } else {
            ScanOutcome.Detected(result.result, modelName, result.viewsUsed, result.viewsTaken, result.failedView)
        }
}
