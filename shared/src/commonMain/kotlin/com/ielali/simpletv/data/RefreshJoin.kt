package com.ielali.simpletv.data

import kotlinx.coroutines.delay

/**
 * Try again on the TV (M7b, boards Sources-offline and State-expired) refreshes one subscription and
 * returns once the refresh is over. A refresh already running for it (the page's, the daily one) is
 * waited for, not started again: a refresh asked for while one runs returns at once (CatalogService),
 * so the wait follows it either way.
 */
object RefreshJoin {
    const val POLL_MS = 500L

    suspend fun refreshOrJoin(running: () -> Boolean, refresh: suspend () -> Unit) {
        if (!running()) refresh()
        while (running()) delay(POLL_MS)
    }
}
