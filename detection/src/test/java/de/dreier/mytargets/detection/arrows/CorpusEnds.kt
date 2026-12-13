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

import de.dreier.mytargets.detection.corpus.CorpusEntry
import java.util.Locale

/**
 * The views of one end in the corpus, for the runs that look at an end rather
 * than a photograph (roll anchor, several photographs per end). The views of
 * an end carry the same truth, carried from its steepest view; its positions
 * are the key. Views listing a different number of hits (the half-drawn ends
 * of 15.9.) get a different key and so never share an end.
 */
internal object CorpusEnds {

    /** The views of one end carry the same truth; its positions are the key. */
    fun endKey(entry: CorpusEntry): String =
        entry.shots.joinToString(";") { shot ->
            shot.position?.let { String.format(Locale.ROOT, "%.4f,%.4f", it.x, it.y) } ?: "-"
        }

    /**
     * [entries] grouped into ends: the same date (`imageName.take(10)`) and
     * the same truth. Only ends of at least two views, each ordered by
     * `imageName`, the ends ordered by their first `imageName`.
     */
    fun groups(entries: List<CorpusEntry>): List<List<CorpusEntry>> =
        entries.groupBy { it.imageName.take(10) + "|" + endKey(it) }.values
            .filter { it.size >= 2 }
            .map { end -> end.sortedBy { it.imageName } }
            .sortedBy { it.first().imageName }
}
