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

import de.dreier.mytargets.detection.geometry.Vec2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Which of several yellow discs is the meant face, when the layout expects
 * one (face-choice design, "Die Regel"). Pure arithmetic, testable without OpenCV.
 */
object FaceChoice {

    /**
     * The most central disc is taken when the second one lies at least this much
     * farther from the image centre (in half diagonals). The middle of the gap
     * measured on the corpus on 2026-11-25: 0.12 (3-spot beside the face) to
     * 0.23 (every other photo with several discs).
     */
    const val MIN_LEAD = 0.17

    /**
     * Beside a lone counted disc, a left-out one keeps the choice open only from
     * this share of its radius on: the size the count itself keeps (YellowDiscs).
     * Smaller ones are flecks; on the corpus of 2026-11-26 the left-out golds
     * that mattered were 0.89 to 1.0 of the counted one.
     */
    const val LONE_RIVAL_SIZE = 0.5

    /** A hint reaches a disc whose centre is at most this many radii away. */
    const val HINT_REACH = 1.5

    sealed interface Choice {
        class Chosen(val disc: Disc) : Choice
        /** [leftOut]: discs the count left out that lie as central as the most central counted one. */
        data class Open(val leftOut: List<Disc> = emptyList()) : Choice
    }

    /**
     * [counted] has at least one disc; [width] x [height] is the working image.
     * [others] are all discs the search found after merging, counted or not:
     * one the count left out (shot-out gold, under half the largest) that lies
     * within [MIN_LEAD] of the most central counted disc, or more central,
     * keeps the choice open, so a clean neighbour is never taken in its place.
     * A lone counted disc is taken unless such a left-out one is at least
     * [LONE_RIVAL_SIZE] of its radius: a shot-out gold in the middle beside the
     * clean gold of a face at the edge (2026-10-06 hall).
     */
    fun choose(counted: List<Disc>, width: Int, height: Int, others: List<Disc> = emptyList()): Choice {
        require(counted.isNotEmpty()) { "a choice needs at least one disc" }
        if (counted.size == 1) {
            val lone = counted.single()
            val rivals = others.filter { other ->
                !same(lone, other) && other.radius >= LONE_RIVAL_SIZE * lone.radius &&
                    centre(other, width, height) < centre(lone, width, height) + MIN_LEAD
            }
            return if (rivals.isEmpty()) Choice.Chosen(lone) else Choice.Open(rivals)
        }
        val byCentre = counted.sortedBy { centre(it, width, height) }
        val a = byCentre[0]
        val b = byCentre[1]
        val lead = centre(b, width, height) - centre(a, width, height)
        val leftOut = others.filter { other ->
            counted.none { same(it, other) } && centre(other, width, height) < centre(a, width, height) + MIN_LEAD
        }
        return if (lead >= MIN_LEAD && !sticksOut(a, width, height) && leftOut.isEmpty()) {
            Choice.Chosen(a)
        } else {
            Choice.Open(leftOut)
        }
    }

    /** Two measurements of one disc: each centre inside the larger radius of the two. */
    private fun same(a: Disc, b: Disc) = distance(a.centre, b.centre) < maxOf(a.radius, b.radius)

    /** [hint] in working pixels; null when no disc of [measured] reaches it. */
    fun byHint(measured: List<Disc>, hint: Vec2): Disc? =
        measured
            .filter { distance(it.centre, hint) <= HINT_REACH * it.radius }
            .minByOrNull { distance(it.centre, hint) }

    /** The disc's centre is nearer an image edge than its radius. */
    fun sticksOut(disc: Disc, width: Int, height: Int): Boolean {
        val c = disc.centre
        val edge = min(min(c.x, width - c.x), min(c.y, height - c.y))
        return edge < disc.radius
    }

    /** Distance to the image centre over half the diagonal: 0 centre, 1 corner. */
    private fun centre(disc: Disc, width: Int, height: Int): Double =
        distance(disc.centre, Vec2(width / 2.0, height / 2.0)) / hypot(width / 2.0, height / 2.0)

    private fun distance(a: Vec2, b: Vec2) = hypot(a.x - b.x, a.y - b.y)
}
