package com.mkkh01.livegametranslator.util

import android.util.Log
import com.mkkh01.livegametranslator.BuildConfig

/**
 * Debug-only logging. Release builds never write recognised text or user data to logcat.
 */
object Logx {
    private const val TAG = "LiveGameTranslator"

    fun d(message: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message)
    }

    fun i(message: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, message)
    }

    fun w(message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.w(TAG, message, throwable)
    }

    fun e(message: String, throwable: Throwable? = null) {
        // Error messages are structural (never contain recognised text) and stay in release too.
        Log.e(TAG, message, throwable)
    }
}
