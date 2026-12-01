package com.ielali.simpletv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One JSON file, one value, one StateFlow. Whole-file rewrite on every change (values are small),
 * written to a temporary file and renamed over the old one, so a reader (an export, the next start)
 * never sees half a file. Changes, backup copies and restores take one lock, so none undoes another.
 */
class JsonStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val lock = Mutex()

    private val _value = MutableStateFlow(load())
    val value: StateFlow<T> = _value.asStateFlow()

    fun current(): T = _value.value

    suspend fun replace(newValue: T): T = lock.withLock { write(newValue) }

    /** Reads, changes and writes as one step: two changes at once (or a restore) never undo each other. */
    suspend fun update(change: (T) -> T): T = lock.withLock { write(change(_value.value)) }

    /** This store's file in a backup (ADR-037), under [name]. */
    fun backup(name: String): BackedUpFile = object : BackedUpFile {
        override val name = name
        override suspend fun snapshot(): ByteArray? = lock.withLock { withContext(Dispatchers.IO) { readBytes(file) } }
        override suspend fun restore(bytes: ByteArray) = lock.withLock {
            withContext(Dispatchers.IO) { AtomicWrite.write(file, bytes) }
            _value.value = load()
        }
    }

    private suspend fun write(newValue: T): T {
        withContext(Dispatchers.IO) { AtomicWrite.write(file, json.encodeToString(serializer, newValue).toByteArray()) }
        _value.value = newValue
        return newValue
    }

    private fun load(): T = runCatching {
        if (file.exists()) json.decodeFromString(serializer, file.readText()) else default()
    }.getOrElse { default() }

    private companion object {
        fun readBytes(f: File): ByteArray? = if (f.isFile) f.readBytes() else null
    }
}

/**
 * One of the household's files in a backup (`Backup.FILES`): read as it is now, or replaced by the
 * backup's copy with the running app switching to it at once.
 */
interface BackedUpFile {
    /** Its name in the backup, relative to the app's files directory. */
    val name: String

    /** The file's bytes, or null when the TV has none. Never half a write. */
    suspend fun snapshot(): ByteArray?

    /** Writes [bytes] in place of the file (temporary file, then rename) and makes its owner read them. */
    suspend fun restore(bytes: ByteArray)
}

/** Writing a whole file so that a crash or a reader sees the old one or the new one, never a mix. */
object AtomicWrite {
    fun write(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            // Some file systems will not rename over an existing file.
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw java.io.IOException("Could not write ${target.name}")
            }
        }
    }
}
