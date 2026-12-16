package com.imaa.gestures.ui

import android.content.Context
import android.content.SharedPreferences

/** User-adjustable cursor settings, shared by the main screen and the service. */
object PointerSettings {
    const val KEY_SPEED = "pointer_speed"
    const val SPEED_MIN = 0.5f
    const val SPEED_MAX = 2.0f
    const val SPEED_DEFAULT = 1.0f
    private const val PREFS = "imaa_settings"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun speed(context: Context): Float =
        prefs(context).getFloat(KEY_SPEED, SPEED_DEFAULT).coerceIn(SPEED_MIN, SPEED_MAX)

    fun setSpeed(context: Context, speed: Float) {
        prefs(context).edit().putFloat(KEY_SPEED, speed.coerceIn(SPEED_MIN, SPEED_MAX)).apply()
    }
}
