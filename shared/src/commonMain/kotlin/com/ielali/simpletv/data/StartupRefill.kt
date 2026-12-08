package com.ielali.simpletv.data

import kotlinx.coroutines.delay

/**
 * What a start does about catalogs the database lost (ADR-038: a new version starts empty). Each
 * subscription with nothing saved is downloaded again; once one is back the guide is read, so a
 * playlist's own guide, which only its catalog names, is not left for twelve hours. A subscription
 * whose film or series list failed with no titles of that kind saved is tried again every
 * [RETRY_MS], at most [RETRIES] times: a film or series channel would otherwise say there is nothing
 * to play until the daily refresh (S8).
 *
 * [refresh] downloads one subscription and answers the kinds it left with no titles because their
 * list failed, or null when the refresh failed.
 */
class StartupRefill(
    private val providers: suspend () -> List<String>,
    private val loaded: suspend (String) -> Boolean,
    private val refresh: suspend (String) -> Set<CatalogType>?,
    private val guide: suspend () -> Unit,
) {
    suspend fun run() {
        var retry = mutableListOf<String>()
        var back = false
        for (p in providers()) {
            if (loaded(p)) continue
            val missing = runCatching { refresh(p) }.getOrNull()
            if (missing == null || missing.isNotEmpty()) retry += p
            if (missing != null) back = true
        }
        if (back) runCatching { guide() }
        repeat(RETRIES) {
            if (retry.isEmpty()) return
            delay(RETRY_MS)
            val current = providers()
            retry = retry.filter { it in current }.filterTo(mutableListOf()) { p ->
                val missing = runCatching { refresh(p) }.getOrNull()
                missing == null || missing.isNotEmpty()
            }
        }
    }

    companion object {
        const val RETRY_MS = 10 * 60_000L
        const val RETRIES = 3
    }
}
