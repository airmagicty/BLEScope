package com.athanas.blescope

import android.app.Application
import android.os.Build
import com.athanas.blescope.ble.ProfileStore
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.ThemeManager
import com.athanas.blescope.settings.DeviceBook
import com.athanas.blescope.settings.AppLanguage
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.log.FileLogSink

class BleApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        if (Build.VERSION.SDK_INT < 33) AppLanguage.applyFromPrefs()
        ThemeManager.apply()
        val sink = FileLogSink(this)
        EventLog.attachSink(sink)
        if (Prefs.keepLogs) {
            EventLog.restore(sink.loadPrevious())
        }
        Knowledge.init(this)
        ProfileStore.init(this)
        DeviceBook.init(this)

        EventLog.info(
            "APP",
            "запуск BLEScope",
            details = "Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}, файл журнала: ${sink.logFile().absolutePath}"
        )

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            EventLog.error(
                "CRASH",
                "необработанное исключение в потоке ${thread.name}",
                throwable = error
            )
            sink.flush()
            previous?.uncaughtException(thread, error)
        }
    }
}
