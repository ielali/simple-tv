package com.ielali.simpletv.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * An imported backup, applied while nothing is running (ADR-037). "Replace" only [stage]s: the
 * backup's files go into [STAGING], a copy of every file they will replace into [PREVIOUS] (each
 * written and synced), and last a [MARKER] is renamed into place listing them, which files existed
 * before, and a phase. At the next start, before any store reads its file, [complete] finishes it:
 *
 * 1. `staged`: every staged file must be there, whole. If one is not, nothing has changed: the
 *    staging goes and the failure is recorded.
 * 2. `forward`: each staged file is renamed over its target. A file no longer staged was moved
 *    before an interruption. If a rename fails, the phase becomes `rollback`.
 * 3. `rollback`: each target gets its [PREVIOUS] copy back, or is deleted if it did not exist.
 *
 * The phase is written (atomically) before each step's work, so a crash anywhere resumes where it
 * stopped and ends with either every backup file or every old one, never a mix. The marker goes only
 * after success or a finished rollback; the outcome is kept in [RESULT] for the page to read.
 *
 * Plain JVM files only, so it is tested on temporary directories; [rename] and [step] let tests make
 * a rename fail or the power go at any step.
 */
class RestoreJournal(
    private val filesDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val rename: (from: File, to: File) -> Boolean = ::defaultRename,
    private val step: (String) -> Unit = {},
) {
    /** How a restore ended: [ok], or not and why. [id] is the one "Replace" gave the page. */
    @Serializable
    data class Outcome(val id: String, val ok: Boolean, val reason: String = "", val at: Long = 0L)

    private class Entry(val name: String, val existed: Boolean, val size: Long)

    private class Marker(val id: String, val phase: String, val reason: String, val entries: List<Entry>)

    private val staging get() = File(filesDir, STAGING)
    private val previous get() = File(filesDir, PREVIOUS)
    private val marker get() = File(filesDir, MARKER)
    private val resultFile get() = File(filesDir, RESULT)

    /** True while a staged restore waits for the next start. */
    fun pending(): Boolean = marker.isFile

    /** The last restore's outcome, or null when there has been none. */
    fun result(): Outcome? = runCatching { json.decodeFromString(Outcome.serializer(), resultFile.readText()) }.getOrNull()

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
            val entries = Backup.FILES.filter { it in files }.map { name ->
                val bytes = files.getValue(name)
                writeSynced(File(staging, name), bytes)
                val target = File(filesDir, name)
                if (target.isFile) writeSynced(File(previous, name), target.readBytes())
                Entry(name, target.isFile, bytes.size.toLong())
            }
            // Last: the marker makes the staging real, and its rename makes that all or nothing.
            writeMarker(Marker(id, PHASE_STAGED, "", entries))
        } catch (e: Exception) {
            marker.delete()
            clearWork()
            throw e
        }
    }

    /**
     * Finishes a staged restore, if there is one, and answers its outcome (null when there was none).
     * Call it before anything reads the household's files. Safe to call again after any interruption.
     */
    @Synchronized
    fun complete(): Outcome? {
        if (!marker.isFile) {
            clearWork()
            return null
        }
        val m = readMarker() ?: return finish(Outcome(idFromDamagedMarker(), ok = false, reason = "The restore's list was damaged", at = clock()))
        var current = m
        if (current.phase == PHASE_STAGED) {
            val missing = current.entries.firstOrNull { e -> File(staging, e.name).let { !it.isFile || !it.canRead() || it.length() != e.size } }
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
                step("moved ${e.name}")
            }
        }
        if (current.phase == PHASE_ROLLBACK) {
            for (e in current.entries) {
                val target = File(filesDir, e.name)
                if (e.existed) {
                    val copy = File(previous, e.name)
                    // A copy already put back (a crash after this step) is simply put back again.
                    val tmp = File(target.parentFile, target.name + ".rollback")
                    writeSynced(tmp, copy.readBytes())
                    if (!defaultRename(tmp, target)) throw IOException("Could not put ${e.name} back")
                } else {
                    target.delete()
                }
                step("rollback ${e.name}")
            }
            return finish(Outcome(current.id, ok = false, reason = current.reason, at = clock()))
        }
        return finish(Outcome(current.id, ok = true, at = clock()))
    }

    /** Records [outcome], then (and only then) drops the marker and the work directories. */
    private fun finish(outcome: Outcome): Outcome {
        val tmp = File(filesDir, "$RESULT.tmp")
        writeSynced(tmp, json.encodeToString(Outcome.serializer(), outcome).toByteArray())
        if (!defaultRename(tmp, resultFile)) throw IOException("Could not record the restore's outcome")
        step("result")
        marker.delete()
        clearWork()
        return outcome
    }

    private fun clearWork() {
        staging.deleteRecursively()
        previous.deleteRecursively()
        File(filesDir, "$MARKER.tmp").delete()
    }

    private fun writeMarker(m: Marker) {
        val text = buildString {
            append("id=").append(m.id).append('\n')
            append("phase=").append(m.phase).append('\n')
            if (m.reason.isNotEmpty()) append("reason=").append(m.reason.replace('\n', ' ')).append('\n')
            for (e in m.entries) append("file=").append(e.name).append('|').append(if (e.existed) 1 else 0).append('|').append(e.size).append('\n')
        }
        val tmp = File(filesDir, "$MARKER.tmp")
        writeSynced(tmp, text.toByteArray())
        if (!defaultRename(tmp, marker)) throw IOException("Could not write the restore's list")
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
                    if (parts.size != 3 || parts[0] !in Backup.FILES) return null
                    entries += Entry(parts[0], parts[1] == "1", parts[2].toLong())
                }
            }
        }
        if (phase !in setOf(PHASE_STAGED, PHASE_FORWARD, PHASE_ROLLBACK) || entries.isEmpty()) null
        else Marker(id, phase, reason, entries)
    }.getOrNull()

    private fun idFromDamagedMarker(): String =
        runCatching { marker.readLines().firstOrNull { it.startsWith("id=") }?.substringAfter('=') }.getOrNull().orEmpty()

    private fun writeSynced(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
    }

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
    }
}
