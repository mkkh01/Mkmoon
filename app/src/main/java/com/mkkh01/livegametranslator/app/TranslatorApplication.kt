package com.mkkh01.livegametranslator.app

import android.app.Application

class TranslatorApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
