package com.ielali.simpletv.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * An imported backup, applied while nothing is running (ADR-037). The page's "Replace" only stages the
 * backup's files in [STAGING] (each written and synced) and then, last, renames a [MARKER] listing
 * them into place; the app then restarts. At the next start, before any store reads its file,
 * [complete] renames each staged file over its target and removes the marker and the staging.
 *
 * - No running code can write the old state back over an import: the process that staged it is gone.
 * - A crash while staging leaves no marker, and the staging is thrown away: the import never happened.
 * - A crash between two renames leaves the marker: the next start finishes the rest. A file already
 *   moved is simply no longer staged.
 *
 * Plain JVM files only, so it is tested on temporary directories.
 */
class RestoreJournal(private val filesDir: File) {

    private val staging get() = File(filesDir, STAGING)
    private val marker get() = File(filesDir, MARKER)

    /** True while a staged restore waits for the next start. */
    fun pending(): Boolean = marker.isFile

    /** Stages [files] (names from [Backup.FILES]) for the next start, replacing any staged before. */
    fun stage(files: Map<String, ByteArray>) {
        val unknown = files.keys - Backup.FILES.toSet()
        require(unknown.isEmpty()) { "Not backup files: $unknown" }
        discard()
        for ((name, bytes) in files) writeSynced(File(staging, name), bytes)
        // Last: the marker makes the staging real, and the rename makes it all or nothing.
        val names = Backup.FILES.filter { it in files }
        val tmp = File(filesDir, "$MARKER.tmp")
        writeSynced(tmp, names.joinToString("\n", postfix = "\n").toByteArray())
        if (!tmp.renameTo(marker)) {
            tmp.delete()
            discard()
            throw IOException("Could not stage the restore")
        }
    }

    /** Throws away a staged restore that has not been completed. */
    fun discard() {
        marker.delete()
        File(filesDir, "$MARKER.tmp").delete()
        staging.deleteRecursively()
    }

    /**
     * Finishes a staged restore, if there is one, and answers the files it put in place. Safe to call
     * again after being cut short. Call it before anything reads the household's files.
     */
    fun complete(): List<String> {
        if (!marker.isFile) {
            staging.deleteRecursively()
            return emptyList()
        }
        val names = marker.readLines().map { it.trim() }.filter { it in Backup.FILES }
        val moved = ArrayList<String>()
        for (name in names) {
            val from = File(staging, name)
            if (!from.isFile) { moved += name; continue } // moved before an interruption
            val to = File(filesDir, name)
            to.parentFile?.mkdirs()
            if (!from.renameTo(to)) {
                to.delete()
                if (!from.renameTo(to)) throw IOException("Could not restore $name")
            }
            moved += name
        }
        marker.delete()
        staging.deleteRecursively()
        return moved
    }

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

        /** Under the files directory: the list of staged files, renamed into place last. */
        const val MARKER = "restore-pending.list"
    }
}
