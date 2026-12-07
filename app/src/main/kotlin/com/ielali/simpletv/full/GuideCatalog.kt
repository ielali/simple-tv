package com.ielali.simpletv.full

import com.ielali.simpletv.data.GuideService
import com.ielali.simpletv.data.Programme
import com.ielali.simpletv.tv.GuideData
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The Guide's data from GuideService (M6), read off the main thread. */
class GuideCatalog(private val guide: GuideService) : GuideData {
    override suspend fun keys(rows: List<LiveChannel>): Map<String, List<String>> =
        withContext(Dispatchers.Default) { guide.gridKeys(rows) }

    override suspend fun programmes(keys: Collection<String>, from: Long, to: Long): Map<String, List<Programme>> =
        guide.programmesIn(keys, from, to)

    override fun keptUntil(): Long = guide.keptUntil()

    override fun limited(source: LiveSource): Boolean = guide.limited(source.id)

    override suspend fun shortGuide(channel: LiveChannel): Boolean = guide.shortGuide(channel)
}
