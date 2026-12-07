package com.ielali.simpletv.data

import kotlinx.serialization.Serializable
import java.io.File

/**
 * When a backup was last downloaded, for Settings' "Last backup" on the page (M7). Its own file, not
 * in the backup: a restore must not bring back another TV's date.
 */
class BackupHistory(file: File) {
    @Serializable data class Info(val lastBackupAt: Long? = null)

    private val store = JsonStore(file, Info.serializer()) { Info() }

    fun lastBackupAt(): Long? = store.current().lastBackupAt

    suspend fun exported(at: Long) { store.update { it.copy(lastBackupAt = at) } }
}
