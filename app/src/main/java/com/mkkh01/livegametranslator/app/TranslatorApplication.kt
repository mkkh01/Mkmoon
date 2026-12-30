package com.mkkh01.livegametranslator.app

import android.app.Application
import com.mkkh01.livegametranslator.util.IncidentLog

class TranslatorApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        IncidentLog.init(this)
        installCrashHandler()
        com.mkkh01.livegametranslator.core.logging.SystemLog.install(this)
        container = AppContainer(this)
    }

    /**
     * Records uncaught exceptions before the process dies, so the next launch can show *why* the
     * app stopped (instead of the user and the developer guessing).
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                IncidentLog.record("CRASH", "thread=${thread.name}", error)
                container.diagnostics.onError("توقف غير متوقع: ${error.javaClass.simpleName}")
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
