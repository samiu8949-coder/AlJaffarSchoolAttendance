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

    fun acquire(context: Context): AutoCloseable {
        processSemaphore.acquire()
        var file: RandomAccessFile? = null
        try {
            file = RandomAccessFile(File(context.filesDir, "school_database_maintenance.lock"), "rw")
            val channel = file.channel
            val lock = channel.lock()
            val heldFile = file
            return AutoCloseable {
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
