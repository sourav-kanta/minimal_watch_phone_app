package com.example.mw_watch_companion

import android.app.Application
import android.content.Context

class MWApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }

    companion object {
        @Volatile
        var appContext: Context? = null
            private set
    }
}
