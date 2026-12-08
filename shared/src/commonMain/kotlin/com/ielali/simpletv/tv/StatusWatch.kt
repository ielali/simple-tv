package com.ielali.simpletv.tv

import com.ielali.simpletv.data.CatalogStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

/**
 * The shell's watch on the subscriptions' refresh statuses (M7b): a refresh has ended, well or not,
 * here or on the page, so Sources' cards, the offline bar and State-expired say what is so now, and
 * so do Films and Series. ShellViewModel runs [follow] over the catalog statuses.
 */
object StatusWatch {

    /** Once per change to any subscription's last refresh or its problem; not for the statuses as they first are. */
    fun changes(statuses: Flow<Map<String, CatalogStatus>>): Flow<Unit> =
        statuses.map { all -> all.mapValues { (_, st) -> st.lastRefresh to st.problem() } }
            .distinctUntilChanged().drop(1).map { }

    suspend fun follow(statuses: Flow<Map<String, CatalogStatus>>, live: LiveController, vararg libraries: LibraryController) {
        changes(statuses).collect {
            live.statusChanged()
            libraries.forEach { it.statusChanged() }
        }
    }
}
