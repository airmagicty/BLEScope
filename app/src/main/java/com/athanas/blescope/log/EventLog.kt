package com.athanas.blescope.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Level { DEBUG, INFO, WARN, ERROR }

data class LogEntry(
    val timeMs: Long,
    val level: Level,
    val tag: String,
    val message: String,
    val details: String? = null,
    val stack: String? = null
) {
    fun render(): String {
        val head = "${EventLog.formatTime(timeMs)} [${level.name}] [$tag] $message"
        val detailPart = details?.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        val stackPart = stack?.let { "\n$it" }.orEmpty()
        return head + detailPart + stackPart
    }

    fun toJson(): String = buildString {
        append("{\"ts\":").append(timeMs)
        append(",\"time\":\"").append(EventLog.formatTime(timeMs)).append('"')
        append(",\"level\":\"").append(level.name).append('"')
        append(",\"tag\":\"").append(tag.escapeJson()).append('"')
        append(",\"msg\":\"").append(message.escapeJson()).append('"')
        if (!details.isNullOrBlank()) append(",\"details\":\"").append(details.escapeJson()).append('"')
        if (!stack.isNullOrBlank()) append(",\"stack\":\"").append(stack.escapeJson()).append('"')
        append('}')
    }
}

private fun String.escapeJson(): String = buildString(length + 16) {
    for (c in this@escapeJson) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append(String.format(Locale.US, "\\u%04x", c.code)) else append(c)
        }
    }
}

/**
 * Журнал приложения с уровнями и сохранением на диск.
 * Пишется синхронно в файл (объём небольшой), поэтому переживает падение
 * процесса: после сбоя записи можно выгрузить и разобрать.
 */
object EventLog {

    private const val MAX_ENTRIES = 5000
    private val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun formatTime(ms: Long): String = synchronized(formatter) { formatter.format(Date(ms)) }

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    @Volatile
    private var sink: FileLogSink? = null

    fun attachSink(fileSink: FileLogSink) {
        sink = fileSink
    }

    fun add(tag: String, message: String) = info(tag, message)

    fun debug(tag: String, message: String, details: String? = null) =
        emit(Level.DEBUG, tag, message, details, null)

    fun info(tag: String, message: String, details: String? = null) =
        emit(Level.INFO, tag, message, details, null)

    fun warn(tag: String, message: String, details: String? = null, throwable: Throwable? = null) =
        emit(Level.WARN, tag, message, details, throwable)

    fun error(tag: String, message: String, details: String? = null, throwable: Throwable? = null) =
        emit(Level.ERROR, tag, message, details, throwable)

    fun emit(
        level: Level,
        tag: String,
        message: String,
        details: String? = null,
        throwable: Throwable? = null
    ) {
        val stack = throwable?.let { error ->
            val writer = StringWriter()
            error.printStackTrace(PrintWriter(writer))
            writer.toString()
        }
        val entry = LogEntry(System.currentTimeMillis(), level, tag, message, details, stack)
        _entries.update { current -> (current + entry).takeLast(MAX_ENTRIES) }
        sink?.write(entry)
    }

    fun clear() {
        _entries.value = emptyList()
        sink?.clearFile()
    }

    fun restore(previous: List<LogEntry>) {
        if (previous.isEmpty()) return
        _entries.update { current -> (previous + current).takeLast(MAX_ENTRIES) }
        info("LOG", "подгружены записи прошлого запуска: ${previous.size}")
    }

    fun flush() {
        sink?.flush()
    }

    fun dump(): String = _entries.value.joinToString("\n") { it.render() }

    fun dumpJsonl(): String = _entries.value.joinToString("\n") { it.toJson() }
}
