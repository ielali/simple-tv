package com.ielali.simpletv.tv

import com.ielali.simpletv.data.Programme
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt

/**
 * One cell of a Guide row: from [start] to [stop] inside the window. [programme] is null for a stretch
 * the guide says nothing about ("No guide data"); otherwise its own times may reach past the window.
 */
data class GuideCell(val start: Long, val stop: Long, val programme: Programme?)

/**
 * The Guide grid's rules (M6, plan Q1): a window of 2.5 hours in half-hour columns, starting at the
 * half hour before the one now falls in (20:41 shows 20:00 to 22:30), paged an hour at a time, never
 * before that start and never past what the guide keeps (GuidePlan.window, a day ahead). Each row is
 * cut into cells that show, at every moment, the programme NowNext calls on then, so the grid and the
 * banner never disagree. Moving across takes a cell's visible start as the focused time; up and down
 * keep that time and land on the cell covering it.
 */
object GuideGrid {
    const val SLOT = 30 * 60_000L
    const val LENGTH = 5 * SLOT
    const val STRIDE = 2 * SLOT
    /** How far ahead the guide is kept (GuidePlan.window). */
    private const val AHEAD = 24 * 60 * 60_000L

    /** The start of the half hour [at] falls in, on the TV's own clock ([tz]). */
    private fun slotOf(at: Long, tz: TimeZone): Long {
        val offset = tz.offsetAt(Instant.fromEpochMilliseconds(at)).totalSeconds * 1000L
        val local = at + offset
        return local - local.mod(SLOT) - offset
    }

    /** Where the window starts when nobody has paged: half an hour before now's half hour. */
    fun liveStart(now: Long, tz: TimeZone): Long = slotOf(now, tz) - SLOT

    fun end(start: Long): Long = start + LENGTH

    /**
     * The furthest the window goes: the last half hour whose window ends within what is kept, a day
     * ahead of now or, when the guide was last read earlier, [until] (a day after that read).
     */
    fun latest(now: Long, tz: TimeZone, until: Long = now + AHEAD): Long =
        maxOf(liveStart(now, tz), slotOf(minOf(until, now + AHEAD) - LENGTH, tz))

    /** The window an hour later, at most [latest]. */
    fun later(start: Long, now: Long, tz: TimeZone, until: Long = now + AHEAD): Long = minOf(start + STRIDE, latest(now, tz, until))

    /** The window an hour earlier, at least [liveStart]. */
    fun earlier(start: Long, now: Long, tz: TimeZone): Long = maxOf(start - STRIDE, liveStart(now, tz))

    /**
     * Cells for a row's [programmes] (in start order, ties in the order written) over the window from
     * [from]: at each moment the programme on is the one that started last of those running, as in
     * NowNext.of, and stretches with none are gaps. Never empty.
     */
    fun cells(programmes: List<Programme>, from: Long): List<GuideCell> {
        val to = end(from)
        val inside = programmes.withIndex().filter { (_, p) -> p.start < to && p.stop > from && p.stop > p.start }
        val cuts = (inside.flatMap { (_, p) -> listOf(p.start, p.stop) } + from + to).filter { it in from..to }.distinct().sorted()
        val out = ArrayList<GuideCell>()
        for (i in 0 until cuts.size - 1) {
            val a = cuts[i]; val b = cuts[i + 1]
            // The one on at [a]: started last; of those starting together, the one written last.
            val on = inside.filter { (_, p) -> p.start <= a && a < p.stop }
                .maxWithOrNull(compareBy({ it.value.start }, { it.index }))?.value
            val last = out.lastOrNull()
            if (last != null && last.programme === on) out[out.size - 1] = last.copy(stop = b) else out += GuideCell(a, b, on)
        }
        return out
    }

    /** The cell covering [time]; before the first, the first; past the last, the last. */
    fun cellAt(cells: List<GuideCell>, time: Long): Int {
        val i = cells.indexOfFirst { it.start <= time && time < it.stop }
        return when {
            i >= 0 -> i
            time < (cells.firstOrNull()?.start ?: 0) -> 0
            else -> cells.lastIndex.coerceAtLeast(0)
        }
    }

    /** The focused time a cell gives when it is reached by moving across: its visible start. */
    fun anchor(cell: GuideCell, from: Long): Long = maxOf(cell.start, from)

    /** Where now falls across the window, 0 to 1, or null when now is outside it. */
    fun nowLine(from: Long, now: Long): Float? =
        if (now < from || now >= end(from)) null else (now - from).toFloat() / LENGTH
}
