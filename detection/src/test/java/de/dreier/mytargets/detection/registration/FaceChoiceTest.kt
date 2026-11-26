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

package de.dreier.mytargets.detection.registration

import com.google.common.truth.Truth.assertThat
import de.dreier.mytargets.detection.geometry.Vec2
import org.junit.Test

/** The face choice rule on a 900 x 1600 working image; half the diagonal is 917.9 px. */
class FaceChoiceTest {

    private val width = 900
    private val height = 1600
    private val halfDiagonal = Math.hypot(450.0, 800.0)

    private fun disc(x: Double, y: Double, r: Double) = Disc(Vec2(x, y), r, 72)

    private fun chosen(choice: FaceChoice.Choice): Disc {
        assertThat(choice).isInstanceOf(FaceChoice.Choice.Chosen::class.java)
        return (choice as FaceChoice.Choice.Chosen).disc
    }

    @Test
    fun aClearlyCentralDiscIsChosen() {
        val a = disc(450.0, 800.0, 40.0)
        val b = disc(100.0, 1500.0, 60.0)
        assertThat(chosen(FaceChoice.choose(listOf(b, a), width, height))).isSameInstanceAs(a)
    }

    @Test
    fun twoDiscsAlmostAsCentralAreOpen() {
        val choice = FaceChoice.choose(
            listOf(disc(450.0, 700.0, 40.0), disc(300.0, 900.0, 35.0)), width, height
        )
        assertThat(choice).isInstanceOf(FaceChoice.Choice.Open::class.java)
    }

    @Test
    fun aLeadJustOverTheLimitIsChosen() {
        val a = disc(450.0, 800.0, 40.0)
        val b = disc(450.0, 800.0 + 0.171 * halfDiagonal, 40.0)
        assertThat(chosen(FaceChoice.choose(listOf(b, a), width, height))).isSameInstanceAs(a)
    }

    @Test
    fun aLeadJustUnderTheLimitIsOpen() {
        val a = disc(450.0, 800.0, 40.0)
        val b = disc(450.0, 800.0 + 0.169 * halfDiagonal, 40.0)
        assertThat(FaceChoice.choose(listOf(b, a), width, height)).isInstanceOf(FaceChoice.Choice.Open::class.java)
    }

    @Test
    fun aCentralDiscThatSticksOutIsOpen() {
        // A: centre 0.458, its centre 30 px from the left edge at radius 42; B: centre 0.901.
        val a = disc(30.0, 800.0, 42.0)
        val b = disc(890.0, 100.0, 40.0)
        assertThat(FaceChoice.sticksOut(a, width, height)).isTrue()
        assertThat(FaceChoice.choose(listOf(a, b), width, height)).isInstanceOf(FaceChoice.Choice.Open::class.java)
    }

    @Test
    fun theLargestDiscDoesNotWinByItsSize() {
        // 11.11.: the face on the floor is nearer the camera and larger.
        val meant = disc(494.0, 750.0, 39.5)
        val floor = disc(115.0, 1518.0, 65.5)
        assertThat(chosen(FaceChoice.choose(listOf(floor, meant), width, height))).isSameInstanceAs(meant)
    }

    @Test
    fun aHintInsideOneAndAHalfRadiiFindsTheDisc() {
        val a = disc(450.0, 800.0, 40.0)
        assertThat(FaceChoice.byHint(listOf(a), Vec2(450.0 + 1.4 * 40, 800.0))).isSameInstanceAs(a)
        assertThat(FaceChoice.byHint(listOf(a), Vec2(450.0 + 1.6 * 40, 800.0))).isNull()
    }

    @Test
    fun aHintBetweenTwoDiscsTakesTheNearer() {
        val left = disc(300.0, 800.0, 100.0)
        val right = disc(500.0, 800.0, 100.0)
        // 120 px from the left (1.2 r), 80 px from the right (0.8 r): both reach, the right is nearer.
        assertThat(FaceChoice.byHint(listOf(left, right), Vec2(420.0, 800.0))).isSameInstanceAs(right)
    }

    @Test
    fun aLeftOutDiscMoreCentralThanTheChosenOneOpensTheChoice() {
        // A shot-out or undersized face in the middle is not counted; the clean
        // neighbour must not win just because the count left the middle out.
        val neighbour = disc(450.0, 1100.0, 40.0)
        val floor = disc(100.0, 100.0, 60.0)
        val middle = disc(450.0, 800.0, 30.0)
        val choice = FaceChoice.choose(listOf(neighbour, floor), width, height, others = listOf(neighbour, floor, middle))

        assertThat(choice).isInstanceOf(FaceChoice.Choice.Open::class.java)
        assertThat((choice as FaceChoice.Choice.Open).leftOut).containsExactly(middle)
    }

    @Test
    fun aLeftOutDiscFarFromTheMiddleDoesNotStopTheChoice() {
        val meant = disc(450.0, 800.0, 40.0)
        val floor = disc(100.0, 1500.0, 60.0)
        val fleck = disc(800.0, 100.0, 10.0)
        val choice = FaceChoice.choose(listOf(meant, floor), width, height, others = listOf(meant, floor, fleck))

        assertThat(chosen(choice)).isSameInstanceAs(meant)
    }

    @Test
    fun aDuplicateOfTheChosenDiscIsNoRival() {
        val meant = disc(450.0, 800.0, 40.0)
        val floor = disc(100.0, 1500.0, 60.0)
        val duplicate = disc(452.0, 801.0, 38.0)
        val choice = FaceChoice.choose(listOf(meant, floor), width, height, others = listOf(duplicate, floor))

        assertThat(chosen(choice)).isSameInstanceAs(meant)
    }

    @Test
    fun aLoneDiscIsChosen() {
        val meant = disc(600.0, 1100.0, 40.0)
        assertThat(chosen(FaceChoice.choose(listOf(meant), width, height, others = listOf(meant)))).isSameInstanceAs(meant)
    }

    @Test
    fun aLoneDiscAtTheEdgeWithAShotOutGoldInTheMiddleIsOpen() {
        // 2026-10-06 hall: only the clean gold of the face below counts, the
        // meant one in the middle is shot out and left out by the count.
        val edge = disc(850.0, 1500.0, 50.0)
        val middle = disc(450.0, 800.0, 46.0)
        val choice = FaceChoice.choose(listOf(edge), width, height, others = listOf(edge, middle))

        assertThat(choice).isInstanceOf(FaceChoice.Choice.Open::class.java)
        assertThat((choice as FaceChoice.Choice.Open).leftOut).containsExactly(middle)
    }

    @Test
    fun aLoneDiscKeepsItsChoiceAgainstSmallFlecks() {
        // Flecks under half its size are what the count drops anyway.
        val meant = disc(600.0, 1100.0, 40.0)
        val fleck = disc(450.0, 800.0, 19.0)
        assertThat(chosen(FaceChoice.choose(listOf(meant), width, height, others = listOf(meant, fleck)))).isSameInstanceAs(meant)
    }

    @Test
    fun aLoneDiscKeepsItsChoiceAgainstALargeOneFartherOut() {
        val meant = disc(450.0, 800.0, 40.0)
        val outer = disc(450.0, 800.0 + 0.35 * halfDiagonal, 40.0)
        assertThat(chosen(FaceChoice.choose(listOf(meant), width, height, others = listOf(meant, outer)))).isSameInstanceAs(meant)
    }

    @Test
    fun aLoneDiscIsNoRivalOfItsOwnDuplicate() {
        val meant = disc(450.0, 800.0, 40.0)
        val duplicate = disc(452.0, 801.0, 38.0)
        assertThat(chosen(FaceChoice.choose(listOf(meant), width, height, others = listOf(duplicate)))).isSameInstanceAs(meant)
    }
}
