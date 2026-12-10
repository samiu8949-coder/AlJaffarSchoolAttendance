package com.aljaffar.attendance

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Semaphore

/**
 * Serializes database file maintenance with WorkManager database writers.
 * The semaphore protects callers in this app process; the file lock also
 * protects against any future secondary app process.
 */
object SchoolDatabaseLock {
    private val processSemaphore = Semaphore(1, true)

    fun acquire(context: Context): java.io.Closeable {
        processSemaphore.acquire()
        var file: RandomAccessFile? = null
        try {
            val openedFile = RandomAccessFile(File(context.filesDir, "school_database_maintenance.lock"), "rw")
            file = openedFile
            val channel = openedFile.channel
            val lock = channel.lock()
            val heldFile = openedFile
            return java.io.Closeable {
                try {
                    lock.release()
                } finally {
                    try {
                        channel.close()
                    } finally {
                        try {
                            heldFile.close()
                        } finally {
                            processSemaphore.release()
                        }
                    }
                }
            }
        } catch (error: Exception) {
            runCatching { file?.close() }
            processSemaphore.release()
            throw error
        }
    }
}
