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

import de.dreier.mytargets.detection.DebugSink
import de.dreier.mytargets.detection.DetectionFailure
import de.dreier.mytargets.detection.registration.FaceRegistrar
import de.dreier.mytargets.detection.registration.RegistrationOutcome
import de.dreier.mytargets.detection.registration.RegistrationRequest
import org.opencv.core.Mat

/** Keeps the requests it was asked with and answers that the face was not found. */
class RecordingRegistrar : FaceRegistrar {
    /** The last request. */
    var request: RegistrationRequest? = null
        private set

    /** Every request, in order. */
    val requests = ArrayList<RegistrationRequest>()

    override fun register(image: Mat, request: RegistrationRequest, debug: DebugSink): RegistrationOutcome {
        this.request = request
        requests += request
        return RegistrationOutcome.Failed(DetectionFailure.FACE_NOT_FOUND, "recorded")
    }
}
