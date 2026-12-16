package com.imaa.gestures

import android.app.Application
import com.imaa.gestures.gesture.Settings

class ImaaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
    }
}
