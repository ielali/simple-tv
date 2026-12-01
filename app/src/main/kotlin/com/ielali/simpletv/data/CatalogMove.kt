package com.ielali.simpletv.data

import com.ielali.simpletv.data.db.CatalogDao
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Moves the catalogs and episodes a TV kept as JSON before M2 into the cache database, once (plan
 * Q1, ADR-038): each file is read in and then deleted, so film channels play at once after the
 * update (S8) without downloading anything. A file that will not read is deleted, and that catalog
 * is downloaded again when it is next needed. Then, when [run]'s `sweep` allows, drops what is cached
 * for subscriptions that are gone.
 */
class CatalogMove(private val dir: File, private val dao: CatalogDao) {
    private val json = Json { ignoreUnknownKeys = true }

    /** [lineupSeries]: by provider, the series ids My channels play, besides those in its catalog. */
    suspend fun run(knownProviders: Set<String>, lineupSeries: Map<String, Set<String>> = emptyMap(), sweep: Boolean = true) {
        val files = dir.listFiles().orEmpty()
        for (f in files.filter { it.name.startsWith("catalog_") && it.name.endsWith(".json") }) {
            runCatching { json.decodeFromString(Catalog.serializer(), f.readText()) }.getOrNull()
                ?.takeIf { it.providerId in knownProviders }
                ?.let { dao.replace(it) }
            f.delete()
        }
        for (f in files.filter { it.name.startsWith("episodes_") && it.name.endsWith(".json") }) {
            episodesOf(f.name, knownProviders, lineupSeries)?.let { (provider, series) ->
                runCatching { json.decodeFromString(ListSerializer(Episode.serializer()), f.readText()) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { dao.putEpisodes(provider, series, it) }
            }
            f.delete()
        }
        files.filter { it.name.endsWith(".json.tmp") }.forEach { it.delete() }
        if (sweep) for (p in dao.providers()) if (p !in knownProviders) dao.deleteProvider(p)
    }

    /**
     * The provider and series of an `episodes_<provider>_<series>.json` file. The old names replaced
     * characters outside [A-Za-z0-9_-] with "_", so the name is matched against the series ids the
     * TV knows (its catalogs' series and My channels' series channels), never turned back into one.
     */
    private suspend fun episodesOf(name: String, knownProviders: Set<String>, lineupSeries: Map<String, Set<String>>): Pair<String, String>? {
        for (p in knownProviders) {
            val prefix = "episodes_${safe(p)}_"
            if (!name.startsWith(prefix)) continue
            val series = dao.seriesIds(p) + lineupSeries[p].orEmpty()
            series.firstOrNull { name == "$prefix${safe(it)}.json" }?.let { return p to it }
        }
        return null
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
