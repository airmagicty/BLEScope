package com.athanas.blescope.log

import org.junit.Assert.assertTrue
import org.junit.Test

class LogEntryTest {

    @Test
    fun rendersLevelTagAndDetails() {
        val entry = LogEntry(0L, Level.WARN, "SPAM", "ошибка запуска", "профиль X")
        val text = entry.render()
        assertTrue(text.contains("[WARN]"))
        assertTrue(text.contains("[SPAM]"))
        assertTrue(text.contains("| профиль X"))
    }

    @Test
    fun escapesJsonSpecials() {
        val entry = LogEntry(0L, Level.ERROR, "T\"ag", "line1\nline2", "d\\x")
        val json = entry.toJson()
        assertTrue(json, json.contains("\\\"ag"))
        assertTrue(json, json.contains("line1\\nline2"))
        assertTrue(json.startsWith("{"))
        assertTrue(json.endsWith("}"))
    }
}
