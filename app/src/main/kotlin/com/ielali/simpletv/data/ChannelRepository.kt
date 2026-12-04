package com.ielali.simpletv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Single source of truth for the channel list.
 *
 * Persisted as one JSON file in app-private storage. Small enough that rewriting the whole file on
 * every change is fine, and it keeps the config web UI's "PUT the whole list" contract trivial.
 */
class ChannelRepository(context: Context) {

    private val file = File(context.filesDir, "channels.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _channels = MutableStateFlow(load())
    val channels: StateFlow<ChannelList> = _channels.asStateFlow()

    fun current(): ChannelList = _channels.value

    /** Replace the whole list. Numbers are validated for uniqueness; ids are filled in when missing. */
    suspend fun replaceAll(list: ChannelList): ChannelList = change { list }

    /** Append channels, giving each a free number after the current highest. */
    suspend fun append(newChannels: List<Channel>): ChannelList = change { existing ->
        var next = (existing.channels.maxOfOrNull { it.number } ?: 0) + 1
        val numbered = newChannels.map { c -> c.copy(number = next++) }
        existing.copy(channels = existing.channels + numbered)
    }

    /** Reads, changes and saves the list in one step (the TV's own edits, M4); [edit] sees the list as stored. */
    suspend fun update(edit: (ChannelList) -> ChannelList): ChannelList = change(edit)

    /** Drop every channel imported from [providerId]. */
    suspend fun removeProvider(providerId: String): ChannelList =
        change { l -> l.copy(channels = l.channels.filterNot { it.providerId == providerId }) }

    /** channels.json in a backup (ADR-037). */
    val backup: BackedUpFile = object : BackedUpFile {
        override val name = "channels.json"
        override suspend fun snapshot(): ByteArray? = mutex.withLock { withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.readBytes() } }
    }

    /** Reads, changes and writes the list as one step, so two changes never undo each other. */
    private suspend fun change(edit: (ChannelList) -> ChannelList): ChannelList = mutex.withLock {
        val normalised = normalise(edit(_channels.value))
        withContext(Dispatchers.IO) { AtomicWrite.write(file, json.encodeToString(normalised).toByteArray()) }
        _channels.value = normalised
        normalised
    }

    private fun load(): ChannelList = runCatching {
        if (file.exists()) json.decodeFromString<ChannelList>(file.readText()) else ChannelList()
    }.getOrElse { ChannelList() }.let { l ->
        // Lineups saved before names were tidied ("Tom &amp; Jerry") read correctly straight away.
        l.copy(channels = l.channels.map { c -> c.copy(name = TextClean.name(c.name).ifBlank { c.name }) })
    }

    companion object {
        /**
         * The lineup as it is saved: numbers unique and at least 1, ids filled in, names tidied. A restored
         * backup goes through it too (BackupContents), so an import keeps the same rules as an edit.
         */
        fun normalise(list: ChannelList): ChannelList {
            val seen = HashSet<Int>()
            val fixed = list.channels
                .sortedBy { it.number }
                .map { c ->
                    var n = c.number.coerceAtLeast(1)
                    while (!seen.add(n)) n++
                    c.copy(
                        id = c.id.ifBlank { UUID.randomUUID().toString() },
                        number = n,
                        name = TextClean.name(c.name).ifBlank { "Channel $n" },
                        url = c.url.trim(),
                    )
                }
            return ChannelList(version = 1, channels = fixed)
        }
    }
}
