package com.fmhytv.adblock

import android.webkit.WebResourceRequest

/**
 * Contrato del motor de bloqueo. La firma de [shouldBlock] imita a la de `adblock-rust`
 * (`Engine::check_network_request(url, source_url, request_type)`) para que la Fase 2 pueda
 * enchufar un `RustAdBlockEngine` (cargado vía UniFFI) sin tocar el WebView: basta con devolverlo
 * desde [AdBlockProvider.create].
 *
 * Las implementaciones deben ser thread-safe: se consultan desde los hilos de red del WebView.
 */
interface AdBlockEngine {
    val name: String
    val ruleCount: Int

    /** Carga costosa (archivos, librería nativa). Idempotente; se llama en segundo plano al iniciar. */
    fun preload()

    /** Bloqueo por host (incluye subdominios). Usado también para la política de navegación. */
    fun isBlockedHost(host: String): Boolean

    /** Decisión por petición completa. Por defecto, solo por host. */
    fun shouldBlock(url: String, host: String?, sourceUrl: String?, type: RequestType): Boolean =
        host != null && isBlockedHost(host)
}

/** Tipos de recurso equivalentes a los de adblock-rust / uBlock. */
enum class RequestType(val adblockName: String) {
    DOCUMENT("document"),
    SUBDOCUMENT("subdocument"),
    SCRIPT("script"),
    STYLESHEET("stylesheet"),
    IMAGE("image"),
    FONT("font"),
    MEDIA("media"),
    XHR("xmlhttprequest"),
    OTHER("other");

    companion object {
        /** El WebView no expone el tipo: se infiere de `Sec-Fetch-Dest` o, en su defecto, de `Accept`. */
        fun from(request: WebResourceRequest): RequestType {
            if (request.isForMainFrame) return DOCUMENT
            val headers = request.requestHeaders
            val dest = headers.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", true) }?.value?.lowercase()
            when (dest) {
                "iframe", "frame" -> return SUBDOCUMENT
                "script" -> return SCRIPT
                "style" -> return STYLESHEET
                "image" -> return IMAGE
                "font" -> return FONT
                "video", "audio", "track" -> return MEDIA
                "empty" -> return XHR
            }
            val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
            return when {
                accept.startsWith("text/html") -> SUBDOCUMENT
                accept.startsWith("text/css") -> STYLESHEET
                accept.startsWith("image/") -> IMAGE
                else -> OTHER
            }
        }
    }
}
