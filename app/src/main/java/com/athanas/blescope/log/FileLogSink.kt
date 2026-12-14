package com.athanas.blescope.log

import android.content.Context
import com.athanas.blescope.settings.Prefs
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Журнал на диске в формате JSONL (одна запись — одна строка).
 * Если «Сохранять журнал» выключено, файл очищается при старте;
 * если включено — прошлые записи подгружаются в общий журнал.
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
        if (!Prefs.keepLogs) {
            runCatching { FileWriter(file, false).use { } }
        }
        synchronized(lock) { openLocked() }
    }

    fun write(entry: LogEntry) {
        val line = entry.toJson()
        try {
            executor.execute { writeNow(line) }
        } catch (_: Exception) {
            writeNow(line)
        }
    }

    fun flush() {
        try {
            executor.submit { }.get(1, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // ignore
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

    /** Записи прошлого запуска (если включено сохранение). */
    fun loadPrevious(limit: Int = 800): List<LogEntry> {
        flush()
        val result = ArrayList<LogEntry>()
        runCatching {
            if (file.exists()) {
                file.forEachLine { line ->
                    val entry = parse(line)
                    if (entry != null) result += entry
                }
            }
        }
        return result.takeLast(limit)
    }

    private fun parse(line: String): LogEntry? = runCatching {
        val json = JSONObject(line)
        LogEntry(
            timeMs = json.optLong("ts"),
            level = runCatching { Level.valueOf(json.optString("level", "INFO")) }
                .getOrDefault(Level.INFO),
            tag = json.optString("tag", "LOG"),
            message = json.optString("msg", ""),
            details = json.optString("details").takeIf { it.isNotBlank() },
            stack = json.optString("stack").takeIf { it.isNotBlank() }
        )
    }.getOrNull()

    fun logFile(): File = file

    private fun writeNow(line: String) {
        synchronized(lock) {
            try {
                if (file.length() > 2_000_000) {
                    closeLocked()
                    file.renameTo(previous)
                    openLocked()
                }
                val out = writer ?: return
                out.write(line)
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
