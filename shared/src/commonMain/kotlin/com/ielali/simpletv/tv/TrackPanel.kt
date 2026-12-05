package com.ielali.simpletv.tv

import com.ielali.simpletv.player.TrackPicker

enum class TrackKind { SUBTITLES, SOUNDTRACK }

/**
 * One line of the subtitles and soundtrack panel. [language]: a language code; for subtitles null is
 * Off and [TrackPicker.ANY] "Any language", offered where some of the file's subtitles name no language. [chosen]: what plays now.
 */
data class TrackRow(val kind: TrackKind, val language: String?, val chosen: Boolean)

/**
 * The film player's subtitles and soundtrack panel (M5 slice 5b, plan Q6): solid, over the playing
 * film, listing only what this file carries. Subtitles first (Off, then each language), then each
 * soundtrack; a file that names no soundtrack language has no soundtrack lines.
 */
data class TrackPanel(val rows: List<TrackRow>, val focus: Int = 0) {
    companion object {
        /** The lines for what the file carries ([report]; null until the engine knows), focus on the subtitles shown. */
        fun of(report: TrackPicker.Report?): TrackPanel {
            val rows = rows(report)
            return TrackPanel(rows, rows.indexOfFirst { it.kind == TrackKind.SUBTITLES && it.chosen }.coerceAtLeast(0))
        }

        /** The panel again for a new [report], the focus kept on the line it was on where that line is still there. */
        fun TrackPanel.with(report: TrackPicker.Report?): TrackPanel {
            val rows = rows(report)
            val was = this.rows.getOrNull(focus)
            val at = rows.indexOfFirst { it.kind == was?.kind && it.language == was.language }
            return TrackPanel(rows, if (at >= 0) at else focus.coerceIn(0, rows.lastIndex))
        }

        private fun keepable(language: String) = TrackPicker.cleanWish(language, allowAny = false) == language

        private fun rows(report: TrackPicker.Report?): List<TrackRow> {
            val shown = report?.subtitlesShown
            val subtitles = buildList {
                add(null)
                if (report?.subtitlesUnlabelled == true) add(TrackPicker.ANY)
                // Only languages the household's choice can keep (a tag such as "French (France)" cannot).
                report?.subtitleLanguages?.filter(::keepable)?.let(::addAll)
            }.map { lang ->
                val chosen = when (lang) {
                    null -> shown == null
                    // Subtitles shown that name no language are the "Any language" line's.
                    TrackPicker.ANY -> shown == ""
                    else -> shown == lang
                }
                TrackRow(TrackKind.SUBTITLES, lang, chosen)
            }
            val sound = report?.audioLanguages.orEmpty().filter(::keepable).map { TrackRow(TrackKind.SOUNDTRACK, it, it == report?.audioShown) }
            return subtitles + sound
        }
    }
}
