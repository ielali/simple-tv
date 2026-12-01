package com.ielali.simpletv.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Makes a directory's entries durable: after a file in it is created, renamed or deleted, the change
 * survives a power cut only once the directory itself is synced. On Android, `Os.fsync` on the
 * directory (`boot/AndroidDirSync`); tests record the calls.
 */
fun interface DirSync {
    fun sync(dir: File)

    companion object {
        /** For plain JVM use, where nothing needs it. */
        val NONE = DirSync { }
    }
}

/**
 * An imported backup, applied while nothing is running (ADR-037). "Replace" only [stage]s: the
 * backup's files go into [STAGING], a copy of every file they will replace into [PREVIOUS] (each
 * written and synced, then their directories), and last a [MARKER] is renamed into place listing
 * them, which files existed before and their sizes, and a phase. At the next start, before any store
 * reads its file, [complete] finishes it:
 *
 * 1. `staged`: every staged file and every copy must be there at its recorded size. If one is not,
 *    nothing has changed: the staging goes and the failure is recorded.
 * 2. `forward`: each staged file is renamed over its target. A file no longer staged was moved
 *    before an interruption. If a rename fails, the phase becomes `rollback`.
 * 3. `rollback`: each target gets its [PREVIOUS] copy back, or is deleted if it did not exist.
 *
 * The phase is written (atomically, and durably) before each step's work, so a crash anywhere resumes
 * where it stopped and ends with either every backup file or every old one, never a mix. The marker
 * goes only after success or a finished rollback, and the copies only once that is durable. If the
 * work itself fails (a full disk during a rollback), the marker stays and the next start tries again;
 * meanwhile the outcome says the restore is not [Outcome.done]. The outcome is also kept in [RESULT]
 * for the page, but that file is advisory: if it cannot be written, this process still reports it.
 *
 * Plain JVM files only, so it is tested on temporary directories; [rename], [write], [dirSync] and
 * [step] let tests make a rename or a write fail, see the syncs, or cut the power at any step.
 */
class RestoreJournal(
    private val filesDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val rename: (from: File, to: File) -> Boolean = ::defaultRename,
    private val step: (String) -> Unit = {},
    private val dirSync: DirSync = DirSync.NONE,
    private val write: (File, ByteArray) -> Unit = ::writeSynced,
) {
    /**
     * How a restore ended: [ok], or not and why. [id] is the one "Replace" gave the page. [done] is
     * false while a restore could not be finished (it stays staged and is tried again at each start).
     */
    @Serializable
    data class Outcome(val id: String, val ok: Boolean, val reason: String = "", val at: Long = 0L, val done: Boolean = true)

    /** What [cancel] did. */
    enum class Cancel { CANCELLED, STARTED, NONE }

    private class Entry(val name: String, val existed: Boolean, val size: Long, val previousSize: Long)

    private class Marker(val id: String, val phase: String, val reason: String, val entries: List<Entry>)

    private val staging get() = File(filesDir, STAGING)
    private val previous get() = File(filesDir, PREVIOUS)
    private val marker get() = File(filesDir, MARKER)
    private val resultFile get() = File(filesDir, RESULT)

    /** The last outcome this process saw, kept in memory in case [RESULT] could not be written. */
    @Volatile private var last: Outcome? = null

    /** True while a staged restore waits (or could not be finished). */
    fun pending(): Boolean = marker.isFile

    /** The waiting restore's id, or null. */
    fun pendingId(): String? = if (pending()) readMarker()?.id ?: idFromDamagedMarker() else null

    /** The waiting restore's phase (`staged`, `forward` or `rollback`), or null. */
    fun phase(): String? = if (pending()) readMarker()?.phase else null

    /** The last restore's outcome, or null when there has been none. */
    fun result(): Outcome? = last ?: runCatching { json.decodeFromString(Outcome.serializer(), resultFile.readText()) }.getOrNull()

    /**
     * Stages [files] (names from [Backup.FILES]) under [id] for the next start. Refuses while another
     * restore is staged: that one is never thrown away for a later one.
     */
    @Synchronized
    fun stage(id: String, files: Map<String, ByteArray>) {
        val unknown = files.keys - Backup.FILES.toSet()
        require(unknown.isEmpty()) { "Not backup files: $unknown" }
        check(!pending()) { "A restore is already staged" }
        // Left over from a staging that never got its marker: it never happened.
        clearWork()
        try {
            val names = Backup.FILES.filter { it in files }
            for (name in names) write(File(staging, name), files.getValue(name))
            syncTree(staging)
            val entries = names.map { name ->
                val target = File(filesDir, name)
                val existed = target.isFile
                val old = if (existed) target.readBytes() else null
                if (old != null) write(File(previous, name), old)
                Entry(name, existed, files.getValue(name).size.toLong(), old?.size?.toLong() ?: -1L)
            }
            if (previous.exists()) syncTree(previous)
            // Last: the marker makes the staging real, and its rename makes that all or nothing.
            writeMarker(Marker(id, PHASE_STAGED, "", entries))
        } catch (e: Exception) {
            marker.delete()
            clearWork()
            throw e
        }
    }

    /**
     * Throws away a restore that has not started: nothing has been touched. One that has started
     * ([Cancel.STARTED]) runs to its end at the next start.
     */
    @Synchronized
    fun cancel(): Cancel {
        if (!pending()) return Cancel.NONE
        val m = readMarker()
        if (m != null && m.phase != PHASE_STAGED) return Cancel.STARTED
        marker.delete()
        dirSync.sync(filesDir)
        clearWork()
        return Cancel.CANCELLED
    }

    /**
     * Finishes a staged restore, if there is one, and answers its outcome (null when there was none).
     * Call it before anything reads the household's files. Safe to call again after any interruption.
     * If the work fails (a full disk), the restore stays staged and the outcome is not [Outcome.done].
     */
    @Synchronized
    fun complete(): Outcome? {
        if (!marker.isFile) {
            clearWork()
            return null
        }
        val m = readMarker() ?: return finish(Outcome(idFromDamagedMarker(), ok = false, reason = "The restore's list was damaged", at = clock()))
        return try {
            run(m)
        } catch (e: IOException) {
            Outcome(m.id, ok = false, reason = "The TV could not finish restoring: ${e.message}", at = clock(), done = false).also { last = it }
        }
    }

    private fun run(m: Marker): Outcome {
        var current = m
        if (current.phase == PHASE_STAGED) {
            val missing = current.entries.firstOrNull { e ->
                !whole(File(staging, e.name), e.size) || (e.existed && !whole(File(previous, e.name), e.previousSize))
            }
            if (missing != null) {
                // Nothing has been touched yet: the TV keeps what it has.
                return finish(Outcome(current.id, ok = false, reason = "The staged ${missing.name} was missing or cut short", at = clock()))
            }
            current = Marker(current.id, PHASE_FORWARD, "", current.entries).also(::writeMarker)
            step("verified")
        }
        if (current.phase == PHASE_FORWARD) {
            for (e in current.entries) {
                val from = File(staging, e.name)
                if (!from.isFile) continue // moved before an interruption
                val to = File(filesDir, e.name)
                to.parentFile?.mkdirs()
                if (!rename(from, to)) {
                    current = Marker(current.id, PHASE_ROLLBACK, "Could not put ${e.name} in place", current.entries).also(::writeMarker)
                    step("rollback started")
                    break
                }
                dirSync.sync(to.parentFile)
                step("moved ${e.name}")
            }
        }
        if (current.phase == PHASE_ROLLBACK) {
            for (e in current.entries) {
                val target = File(filesDir, e.name)
                if (e.existed) {
                    // A copy already put back (a crash after this step) is simply put back again.
                    val tmp = File(target.parentFile, target.name + ".rollback")
                    write(tmp, File(previous, e.name).readBytes())
                    if (!defaultRename(tmp, target)) throw IOException("Could not put ${e.name} back")
                } else {
                    target.delete()
                }
                dirSync.sync(target.parentFile)
                step("rollback ${e.name}")
            }
            return finish(Outcome(current.id, ok = false, reason = current.reason, at = clock()))
        }
        return finish(Outcome(current.id, ok = true, at = clock()))
    }

    private fun whole(f: File, size: Long) = f.isFile && f.canRead() && f.length() == size

    /**
     * Records [outcome] (best effort: the targets are already consistent), then drops the marker, makes
     * that durable, and only then the staging and the copies.
     */
    private fun finish(outcome: Outcome): Outcome {
        last = outcome
        runCatching {
            val tmp = File(filesDir, "$RESULT.tmp")
            write(tmp, json.encodeToString(Outcome.serializer(), outcome).toByteArray())
            if (!defaultRename(tmp, resultFile)) throw IOException("rename")
        }.onFailure { File(filesDir, "$RESULT.tmp").delete() }
        step("result")
        marker.delete()
        dirSync.sync(filesDir)
        clearWork()
        return outcome
    }

    private fun clearWork() {
        staging.deleteRecursively()
        previous.deleteRecursively()
        File(filesDir, "$MARKER.tmp").delete()
    }

    /** Syncs [root] and every directory under it (`guide/` holds a backup file). */
    private fun syncTree(root: File) {
        root.walkBottomUp().filter { it.isDirectory }.forEach(dirSync::sync)
    }

    private fun writeMarker(m: Marker) {
        val text = buildString {
            append("id=").append(m.id).append('\n')
            append("phase=").append(m.phase).append('\n')
            if (m.reason.isNotEmpty()) append("reason=").append(m.reason.replace('\n', ' ')).append('\n')
            for (e in m.entries) {
                append("file=").append(e.name).append('|').append(if (e.existed) 1 else 0).append('|')
                    .append(e.size).append('|').append(e.previousSize).append('\n')
            }
        }
        val tmp = File(filesDir, "$MARKER.tmp")
        write(tmp, text.toByteArray())
        if (!defaultRename(tmp, marker)) throw IOException("Could not write the restore's list")
        dirSync.sync(filesDir)
    }

    /** The marker, or null when it is unreadable or names anything outside [Backup.FILES]. */
    private fun readMarker(): Marker? = runCatching {
        var id = ""; var phase = ""; var reason = ""
        val entries = ArrayList<Entry>()
        for (line in marker.readLines()) {
            val key = line.substringBefore('=', ""); val value = line.substringAfter('=', "")
            when (key) {
                "id" -> id = value
                "phase" -> phase = value
                "reason" -> reason = value
                "file" -> {
                    val parts = value.split('|')
                    if (parts.size != 4 || parts[0] !in Backup.FILES) return null
                    entries += Entry(parts[0], parts[1] == "1", parts[2].toLong(), parts[3].toLong())
                }
            }
        }
        if (phase !in setOf(PHASE_STAGED, PHASE_FORWARD, PHASE_ROLLBACK) || entries.isEmpty()) null
        else Marker(id, phase, reason, entries)
    }.getOrNull()

    private fun idFromDamagedMarker(): String =
        runCatching { marker.readLines().firstOrNull { it.startsWith("id=") }?.substringAfter('=') }.getOrNull().orEmpty()

    companion object {
        /** Under the files directory: the staged files, by their names in the backup. */
        const val STAGING = "restore-pending"

        /** Under the files directory: copies of the files a restore replaces, for a rollback. */
        const val PREVIOUS = "restore-previous"

        /** Under the files directory: the restore's id, phase and files, renamed into place last. */
        const val MARKER = "restore-pending.list"

        /** Under the files directory: how the last restore ended. */
        const val RESULT = "restore-result.json"

        private const val PHASE_STAGED = "staged"
        private const val PHASE_FORWARD = "forward"
        private const val PHASE_ROLLBACK = "rollback"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** Rename over an existing file; where the file system will not, delete it first. */
        fun defaultRename(from: File, to: File): Boolean = from.renameTo(to) || (to.delete() && from.renameTo(to))

        /** Writes [bytes] to [target] and syncs the file. */
        fun writeSynced(target: File, bytes: ByteArray) {
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
        }
    }
}
