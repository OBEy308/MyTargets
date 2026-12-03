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

import com.google.common.truth.Truth.assertThat
import de.dreier.mytargets.detection.corpus.CorpusEntry
import de.dreier.mytargets.detection.corpus.SpotPosition
import de.dreier.mytargets.detection.corpus.TruthShot
import org.junit.Test

class CorpusEndsTest {

    private fun entry(name: String, x: Double) = CorpusEntry(
        imageName = name, image = null, camera = null, capture = null, target = null, shotsPerEnd = 1,
        shots = listOf(TruthShot(scoringRing = 1, position = SpotPosition(0, x, 0.1))),
        unresolvedArrows = 0, registration = null
    )

    @Test
    fun theSameTruthOnTwoDatesIsTwoEnds() {
        val groups = CorpusEnds.groups(listOf(entry("2026-12-01_a.jpg", 0.2), entry("2026-12-02_a.jpg", 0.2)))
        assertThat(groups).isEmpty()
    }

    @Test
    fun viewsOfOneDateWithTheSameTruthAreOneEnd() {
        val b = entry("2026-12-01_b.jpg", 0.2)
        val a = entry("2026-12-01_a.jpg", 0.2)
        val other = entry("2026-12-01_c.jpg", 0.3)
        val groups = CorpusEnds.groups(listOf(b, other, a))
        assertThat(groups).containsExactly(listOf(a, b))
    }

    @Test
    fun endsAreOrderedByTheirFirstView() {
        val late = listOf(entry("2026-12-02_x.jpg", 0.2), entry("2026-12-02_y.jpg", 0.2))
        val early = listOf(entry("2026-12-01_x.jpg", 0.2), entry("2026-12-01_y.jpg", 0.2))
        assertThat(CorpusEnds.groups(late + early)).containsExactly(early, late).inOrder()
    }
}
