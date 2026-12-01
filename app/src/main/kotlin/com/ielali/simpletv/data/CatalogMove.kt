package com.ielali.simpletv.data

import com.ielali.simpletv.data.db.CatalogDao
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Moves the catalogs and episodes a TV kept as JSON before M2 into the cache database, once (plan
 * Q1, ADR-038): each file is read in and then deleted, so film channels play at once after the
 * update (S8) without downloading anything. A file that will not read is deleted, and that catalog
 * is downloaded again when it is next needed. Then drops the catalogs of subscriptions that are gone.
 */
class CatalogMove(private val dir: File, private val dao: CatalogDao) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun run(knownProviders: Set<String>) {
        val files = dir.listFiles().orEmpty()
        for (f in files.filter { it.name.startsWith("catalog_") && it.name.endsWith(".json") }) {
            runCatching { json.decodeFromString(Catalog.serializer(), f.readText()) }.getOrNull()
                ?.takeIf { it.providerId in knownProviders }
                ?.let { dao.replace(it) }
            f.delete()
        }
        for (f in files.filter { it.name.startsWith("episodes_") && it.name.endsWith(".json") }) {
            episodesOf(f.name, knownProviders)?.let { (provider, series) ->
                runCatching { json.decodeFromString(ListSerializer(Episode.serializer()), f.readText()) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { dao.putEpisodes(provider, series, it) }
            }
            f.delete()
        }
        files.filter { it.name.endsWith(".json.tmp") }.forEach { it.delete() }
        for (p in dao.providers()) if (p !in knownProviders) dao.deleteProvider(p)
    }

    /**
     * The provider and series of an `episodes_<provider>_<series>.json` file. The old names replaced
     * characters outside [A-Za-z0-9_-] with "_", so a series id is only trusted when it had none.
     */
    private fun episodesOf(name: String, knownProviders: Set<String>): Pair<String, String>? {
        val rest = name.removePrefix("episodes_").removeSuffix(".json")
        val provider = knownProviders.filter { rest.startsWith(safe(it) + "_") }.maxByOrNull { it.length } ?: return null
        val series = rest.removePrefix(safe(provider) + "_")
        return if (series.isNotEmpty() && safe(series) == series) provider to series else null
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
