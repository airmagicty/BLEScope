package com.athanas.blescope.log

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Дописывающее хранилище журнала: одна строка — одна запись.
 * Запись идёт в отдельном потоке, чтобы не тормозить UI на потоке
 * уведомлений; flush() дожидается очереди (важно при падении процесса).
 * Файл ротируется по достижении 2 МБ.
 */
class FileLogSink(context: Context) {

    private val dir = File(context.filesDir, "logs")
    private val file = File(dir, "blescope.log")
    private val previous = File(dir, "blescope.old.log")
    private val lock = Any()
    private var writer: BufferedWriter? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "blescope-log").apply { isDaemon = true }
    }

    init {
        dir.mkdirs()
        synchronized(lock) { openLocked() }
    }

    fun write(entry: LogEntry) {
        try {
            executor.execute { writeNow(entry) }
        } catch (_: Exception) {
            writeNow(entry)
        }
    }

    fun flush() {
        try {
            executor.submit { }.get(1, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // ignore: журнал не должен мешать падению и завершению процесса
        }
    }

    fun clearFile() {
        try {
            executor.execute {
                synchronized(lock) {
                    closeLocked()
                    runCatching { file.delete() }
                    openLocked()
                }
            }
        } catch (_: Exception) {
            // ignore
        }
    }

    fun logFile(): File = file

    private fun writeNow(entry: LogEntry) {
        synchronized(lock) {
            try {
                if (file.length() > 2_000_000) {
                    closeLocked()
                    file.renameTo(previous)
                    openLocked()
                }
                val out = writer ?: return
                out.write(entry.render())
                out.newLine()
                out.flush()
            } catch (_: Exception) {
                // Ошибка записи журнала не должна ронять приложение.
            }
        }
    }

    private fun openLocked() {
        writer = try {
            BufferedWriter(FileWriter(file, true))
        } catch (_: Exception) {
            null
        }
    }

    private fun closeLocked() {
        try {
            writer?.close()
        } catch (_: Exception) {
            // ignore
        }
        writer = null
    }
}
