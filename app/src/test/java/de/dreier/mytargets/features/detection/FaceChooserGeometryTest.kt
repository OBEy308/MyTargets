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
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FaceChooserGeometryTest {

    @Test
    fun aPortraitPhotoInALandscapeViewIsCentredWithBars() {
        val fitted = FaceChooserGeometry.fitted(900, 1600, 1000, 1000)

        assertEquals(218.75, fitted.left, 1e-9)
        assertEquals(562.5, fitted.width, 1e-9)
        assertEquals(0.0, fitted.top, 1e-9)
        assertEquals(1000.0, fitted.height, 1e-9)
    }

    @Test
    fun aTapIsMappedBackRelative() {
        val tap = assertNotNull(FaceChooserGeometry.relativeTap(500.0, 500.0, 900, 1600, 1000, 1000))

        assertEquals(0.5, tap.x, 1e-9)
        assertEquals(0.5, tap.y, 1e-9)
    }

    @Test
    fun aTapInTheLetterboxIsNoTap() {
        assertNull(FaceChooserGeometry.relativeTap(100.0, 500.0, 900, 1600, 1000, 1000))
    }

    @Test
    fun aLandscapePhotoMapsItsCornerBack() {
        // 1600 x 900 in 1000 x 1000: top 218.75, height 562.5.
        val tap = assertNotNull(FaceChooserGeometry.relativeTap(1000.0, 218.75 + 562.5, 1600, 900, 1000, 1000))

        assertEquals(Vec2(1.0, 1.0), tap)
    }
}
