package com.ielali.simpletv.boot

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.ielali.simpletv.data.DirSync
import java.io.File

/**
 * [DirSync] on Android: `fsync` on the directory itself, so a rename or a delete in it is durable. A
 * file system that refuses to sync a directory (EINVAL on some) leaves it to the kernel's own writeback:
 * the restore is still correct, only less sure to survive a power cut at that very moment.
 */
object AndroidDirSync : DirSync {
    override fun sync(dir: File) {
        val fd = try {
            Os.open(dir.path, OsConstants.O_RDONLY, 0)
        } catch (e: ErrnoException) {
            return
        }
        try {
            Os.fsync(fd)
        } catch (e: ErrnoException) {
            // See above.
        } finally {
            Os.close(fd)
        }
    }
}
