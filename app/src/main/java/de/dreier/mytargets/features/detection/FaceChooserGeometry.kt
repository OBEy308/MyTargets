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

import de.dreier.mytargets.detection.geometry.Vec2
import kotlin.math.min

/** Where the face chooser draws the photo, and what a tap means; pure, so it is tested on the JVM. */
object FaceChooserGeometry {

    /** The photo's rectangle in view pixels. */
    data class Fitted(val left: Double, val top: Double, val width: Double, val height: Double)

    /** The photo's rectangle inside a view of [viewW] x [viewH], fit-centre. */
    fun fitted(photoW: Int, photoH: Int, viewW: Int, viewH: Int): Fitted {
        val scale = min(viewW.toDouble() / photoW, viewH.toDouble() / photoH)
        val width = photoW * scale
        val height = photoH * scale
        return Fitted((viewW - width) / 2, (viewH - height) / 2, width, height)
    }

    /** A tap in view pixels as a point relative to the photo, or null on the bars beside it. */
    fun relativeTap(tapX: Double, tapY: Double, photoW: Int, photoH: Int, viewW: Int, viewH: Int): Vec2? {
        val f = fitted(photoW, photoH, viewW, viewH)
        val x = (tapX - f.left) / f.width
        val y = (tapY - f.top) / f.height
        return if (x in 0.0..1.0 && y in 0.0..1.0) Vec2(x, y) else null
    }
}
