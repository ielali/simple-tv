package com.ielali.simpletv.data

import kotlinx.serialization.Serializable

/**
 * Details about one film or series: from the provider's own details call (Xtream `get_vod_info` /
 * `get_series_info`, no key needed) and, with a TMDB key, from The Movie Database (official ratings
 * per country, posters, trailers). Cached on the TV per subscription.
 */
@Serializable
data class FilmMeta(
    val itemId: String,
    val type: CatalogType,
    val tmdbId: Long? = null,
    /**
     * How TMDB was matched: "id" (the provider gave its TMDB id), "title" (search by title and year)
     * or "kept" (the entry that marked the title adult, asked again though it is not known how it
     * was first matched; see [replacing]).
     */
    val matched: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val plot: String? = null,
    val cast: List<String> = emptyList(),
    val director: String? = null,
    val genres: List<String> = emptyList(),
    val year: String? = null,
    /** Score out of 10. */
    val score: Double? = null,
    /** A film's length in minutes, when the provider's details give one. */
    val minutes: Int? = null,
    /** YouTube video id of a trailer. */
    val trailer: String? = null,
    /** IMDb title id ("tt0042546"), for a link to the film's IMDb page. */
    val imdbId: String? = null,
    /** Official rating by country code (TMDB), e.g. "AU" -> "PG". */
    val certs: Map<String, String> = emptyMap(),
    /** The provider's own age label when it gives one ("16+"); shown, never used for rules. */
    val providerRating: String? = null,
    val adult: Boolean = false,
    /**
     * The TMDB entry that marked the title [adult]: the only one whose answer takes the mark off
     * again. Null on a record kept before this was noted, where [tmdbId] is that entry.
     */
    val adultBy: Long? = null,
    val fetchedAt: Long = 0L,
    /** When TMDB was asked (0 = never, e.g. no key); lets the TV fill in TMDB later. */
    val tmdbAt: Long = 0L,
) {
    companion object {
        fun key(type: CatalogType, id: String) = (if (type == CatalogType.SERIES) "s:" else "f:") + id

        /** [matched] for the entry that marked a title adult, asked again by its id. */
        const val KEPT = "kept"
    }
    val key: String get() = key(type, itemId)

    /**
     * This record, fetched anew, taking [before]'s place. A title TMDB marked adult stays marked until
     * the TMDB entry that set the mark answers about it again ([withTmdb]): a refresh that cannot
     * reach TMDB, that TMDB refuses, or that runs with the key gone would otherwise hand an adult title
     * back to the screen and to film channels (plan Q8, "never play adult titles").
     *
     * So the entry that set the mark is kept with it ([adultBy]). When the provider names no entry of
     * its own, that one comes along as the entry to ask, by its id: it is the one that can take the
     * mark off, and searched by name again, TMDB could match another film of that name.
     */
    fun replacing(before: FilmMeta?): FilmMeta {
        if (before?.adult != true || adult) return this
        val by = before.adultBy ?: before.tmdbId
        val marked = copy(adult = true, adultBy = by)
        if (tmdbId != null || by == null) return marked
        return marked.copy(tmdbId = by, matched = if (by == before.tmdbId) before.matched else KEPT)
    }

    /**
     * TMDB's details win where it has them; the provider's fill the gaps. An adult mark is TMDB's to
     * set by any entry, and to take off only by the entry that set it: the provider may name another
     * entry for the title, or a search by name may find one, and that one's word is not about the mark.
     */
    fun withTmdb(d: TmdbApi.Details, id: Long, how: String, now: Long): FilmMeta {
        val kept = adult && !d.adult && adultBy != null && adultBy != id
        return copy(
            tmdbId = id,
            matched = how,
            poster = d.poster ?: poster,
            backdrop = d.backdrop ?: backdrop,
            plot = d.plot ?: plot,
            cast = d.cast.ifEmpty { cast },
            director = d.director ?: director,
            genres = d.genres.ifEmpty { genres },
            year = d.year ?: year,
            score = d.score ?: score,
            trailer = d.trailer ?: trailer,
            imdbId = d.imdbId ?: imdbId,
            certs = d.certs,
            adult = d.adult || kept,
            adultBy = if (d.adult) id else adultBy.takeIf { kept },
            tmdbAt = now,
        )
    }
}

/** One official rating of a country, as TMDB lists them; [order] goes from mildest to strongest. */
@Serializable
data class Cert(val certification: String, val meaning: String = "", val order: Int = 0)

/** Official rating systems by country, for films and for TV series. */
@Serializable
data class CertLists(
    val movie: Map<String, List<Cert>> = emptyMap(),
    val tv: Map<String, List<Cert>> = emptyMap(),
    val fetchedAt: Long = 0L,
) {
    fun of(type: CatalogType, country: String): List<Cert> =
        (if (type == CatalogType.SERIES) tv else movie)[country.uppercase()].orEmpty().sortedBy { it.order }
}

/** Which films a film channel may play, from the caregiver's rating rules (PlaylistSpec). */
object RatingRules {

    /** The household's rating country: the one chosen on the page, else the TV's own region. */
    fun country(chosen: String?, tvRegion: String?): String =
        chosen?.trim()?.uppercase()?.takeIf { it.length == 2 }
            ?: tvRegion?.trim()?.uppercase()?.takeIf { it.length == 2 }
            ?: "US"

    fun hasRules(spec: PlaylistSpec) = spec.maxRating != null || spec.minScore != null

    fun certOf(meta: FilmMeta?, country: String): String? = meta?.certs?.get(country.uppercase())?.takeIf { it.isNotBlank() }

    /**
     * Unchecked films (no details yet) only play when the channel has no rating rules, so a
     * family channel never shows something it has not checked. Adult titles are left out whenever
     * [hideAdult] is on. A film without a rating (or without a score, when a minimum score is set)
     * plays unless the channel leaves such films out.
     */
    fun allowed(meta: FilmMeta?, spec: PlaylistSpec, country: String, lists: CertLists?, hideAdult: Boolean): Boolean {
        if (meta == null) return !hasRules(spec)
        if (hideAdult && meta.adult) return false
        spec.minScore?.let { min ->
            val s = meta.score
            if (s == null) { if (spec.skipUnrated) return false } else if (s < min) return false
        }
        spec.maxRating?.let { max ->
            val scale = lists?.of(meta.type, country).orEmpty()
            val limit = scale.firstOrNull { it.certification.equals(max, true) }?.order
            val cert = certOf(meta, country)
            val order = cert?.let { c -> scale.firstOrNull { it.certification.equals(c, true) }?.order }
            when {
                limit == null -> Unit // the chosen rating is not in this country's list: no limit
                order == null -> if (spec.skipUnrated) return false
                order > limit -> return false
            }
        }
        return true
    }
}
