package com.fmhytv.ui.player

import android.content.Context

/**
 * Preferencias del reproductor que sobreviven entre películas. Por ahora, el idioma de subtítulos:
 * si elegiste subtítulos en español, la próxima película arranca con español si los hay.
 */
class PlayerPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("player", Context.MODE_PRIVATE)

    /** Código de idioma (BCP 47) o `null` si el último pedido fue "Desactivados" o nunca se eligió. */
    var textLanguage: String?
        get() = prefs.getString(KEY_TEXT_LANGUAGE, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_TEXT_LANGUAGE, value.orEmpty()).apply()

    private companion object {
        const val KEY_TEXT_LANGUAGE = "textLanguage"
    }
}
