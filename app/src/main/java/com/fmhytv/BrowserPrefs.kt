package com.fmhytv

import android.content.Context

/** Preferencias del navegador que sobreviven entre sesiones. */
class BrowserPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("browser", Context.MODE_PRIVATE)

    /** Modo liviano (por defecto activado): sin animaciones/sombras/blur e imágenes más chicas. */
    var liteMode: Boolean
        get() = prefs.getBoolean(KEY_LITE, true)
        set(value) = prefs.edit().putBoolean(KEY_LITE, value).apply()

    private companion object {
        const val KEY_LITE = "liteMode"
    }
}
