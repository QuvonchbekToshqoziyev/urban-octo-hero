package com.quvonchbek.herolite

import android.content.Context
import android.content.SharedPreferences

class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("teleqr_settings", Context.MODE_PRIVATE)

    companion object {
        const val KEY_DEFAULT_ZOOM = "pref_default_zoom"
        const val KEY_HAPTIC = "pref_haptic"
        const val KEY_AUTO_COPY = "pref_auto_copy"
        const val KEY_AUTO_OPEN = "pref_auto_open"
        const val KEY_AUTO_STOP_ON_EXIT = "pref_auto_stop_on_exit"
        const val KEY_TARGET_PACKAGE = "pref_target_package"
        const val KEY_TARGET_APP_NAME = "pref_target_app_name"
        const val KEY_BUBBLE_SIZE = "pref_bubble_size"

        const val DEFAULT_TARGET_PKG = "com.studyspace.student"
        const val DEFAULT_TARGET_NAME = "Study Space (Hero Study)"
    }

    var defaultZoom: Float
        get() = prefs.getFloat(KEY_DEFAULT_ZOOM, 3.0f)
        set(value) = prefs.edit().putFloat(KEY_DEFAULT_ZOOM, value).apply()

    var isHapticEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC, value).apply()

    var isAutoCopyEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_COPY, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_COPY, value).apply()

    var isAutoOpenEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_OPEN, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_OPEN, value).apply()

    var isAutoStopOnExit: Boolean
        get() = prefs.getBoolean(KEY_AUTO_STOP_ON_EXIT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_STOP_ON_EXIT, value).apply()

    var targetPackage: String
        get() = prefs.getString(KEY_TARGET_PACKAGE, DEFAULT_TARGET_PKG) ?: DEFAULT_TARGET_PKG
        set(value) = prefs.edit().putString(KEY_TARGET_PACKAGE, value).apply()

    var targetAppName: String
        get() = prefs.getString(KEY_TARGET_APP_NAME, DEFAULT_TARGET_NAME) ?: DEFAULT_TARGET_NAME
        set(value) = prefs.edit().putString(KEY_TARGET_APP_NAME, value).apply()

    var bubbleSizeDp: Int
        get() = prefs.getInt(KEY_BUBBLE_SIZE, 56)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_SIZE, value).apply()
}
