package com.fmhytv.ui.browser

import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class StreamKind { HLS, DASH }

data class CapturedStream(
    val url: String,
    val headers: Map<String, String>,
    val kind: StreamKind,
    val capturedAt: Long = SystemClock.elapsedRealtime(),
    /** Subtítulos externos que el reproductor del sitio ya descargó en esta página. */
    val subtitles: List<CapturedSubtitle> = emptyList(),
)

/** Archivo de subtítulos (.vtt/.srt/.ass) pedido por la página, con sus cabeceras. */
@Serializable
data class CapturedSubtitle(
    val url: String,
    val headers: Map<String, String>,
    val mimeType: String,
    val language: String?,
    val label: String,
)

/**
 * Detecta manifiestos de video (`.m3u8` / `.mpd`) entre las peticiones del WebView y captura las
 * cabeceras necesarias para reproducirlos fuera de él.
 *
 * Thread-safe: `shouldInterceptRequest` llega desde varios hilos de red.
 *
 * Debounce:
 * - Tras una detección se ignora cualquier otra durante [debounceMs] (el master playlist suele
 *   llegar primero y luego las variantes `index-720.m3u8`, que no interesan).
 * - Cada manifiesto ignorado extiende esa ventana: una ráfaga (master, video, audio, subtítulos, y
 *   las recargas de un directo) cuenta como una sola reproducción. Si no, cuando el master caía en
 *   la ventana se terminaba capturando una variante de solo video: sin audio alternativo ni
 *   subtítulos (ArrowTV).
 * - La misma URL no vuelve a disparar hasta pasados [sameUrlCooldownMs].
 * - Mientras el reproductor nativo está abierto el sniffer queda suspendido.
 *
 * Intención: solo se captura dentro de [userWindowMs] después de un OK (o un clic del cursor) en
 * la página. Toda reproducción real empieza así (tarjeta → detalle → Play); los avances que la
 * portada reproduce sola (Cno carga un HLS de 1440p al abrir) se quedan en la web.
 */
class StreamSniffer(
    private val debounceMs: Long = 4_000,
    private val sameUrlCooldownMs: Long = 20_000,
    // Generoso: en el Chromecast un embed puede tardar casi un minuto en pedir el manifiesto.
    private val userWindowMs: Long = 90_000,
) {
    @Volatile
    private var userActionAt = Long.MIN_VALUE / 2

    /** El usuario hizo clic en la página: lo que se reproduzca en los próximos segundos es suyo. */
    fun onUserAction() {
        userActionAt = SystemClock.elapsedRealtime()
    }

    @Volatile
    private var suspended = false
    private var lastFireAt = 0L
    private var lastSeenAt = 0L
    private var lastUrl: String? = null

    /** URL del último documento de iframe visto: mejor Referer que la página principal. */
    @Volatile
    private var lastFrameUrl: String? = null

    /** Hosts cuyos streams ExoPlayer no pudo leer: en esta sesión se reproducen en la web. */
    private val webOnlyHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Subtítulos vistos, por URL (en orden de llegada), con la página donde aparecieron: al abrir el
     * reproductor solo se ofrecen los de la página actual (en una SPA, los de otra película no).
     */
    private val subtitles = LinkedHashMap<String, Pair<String, CapturedSubtitle>>()

    fun preferWeb(streamUrl: String) {
        Uri.parse(streamUrl).host?.let { webOnlyHosts += it }
    }

    fun observe(request: WebResourceRequest, pageUrl: String?, userAgent: String) {
        if (request.isForMainFrame) return
        val dest = header(request.requestHeaders, "Sec-Fetch-Dest")?.lowercase()
        if (dest == "iframe" || dest == "frame") lastFrameUrl = request.url.toString()
        if (!request.method.equals("GET", ignoreCase = true)) return
        val mime = detectSubtitleMime(request.url) ?: return
        val url = request.url.toString()
        val language = guessLanguage(url)
        val subtitle = CapturedSubtitle(
            url = url,
            headers = buildHeaders(request, url, pageUrl, userAgent),
            mimeType = mime,
            language = language,
            label = languageLabel(language) ?: "Subtítulo",
        )
        synchronized(subtitles) {
            subtitles.remove(url)
            subtitles[url] = pageKey(pageUrl) to subtitle
            while (subtitles.size > MAX_SUBTITLES) subtitles.remove(subtitles.keys.first())
        }
    }

    /** Subtítulos externos vistos en [pageUrl], el más reciente primero. */
    fun subtitlesFor(pageUrl: String?): List<CapturedSubtitle> {
        val key = pageKey(pageUrl)
        return synchronized(subtitles) {
            subtitles.values.filter { it.first == key }.map { it.second }.asReversed().take(MAX_OFFERED)
        }
    }

    fun inspect(request: WebResourceRequest, pageUrl: String?, userAgent: String): CapturedStream? {
        if (suspended) return null
        if (!request.method.equals("GET", ignoreCase = true)) return null
        val kind = detectKind(request.url) ?: return null
        if (request.url.host in webOnlyHosts) return null
        if (SystemClock.elapsedRealtime() - userActionAt > userWindowMs) return null
        val url = request.url.toString()

        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            val inBurst = now - lastSeenAt < debounceMs
            lastSeenAt = now
            if (inBurst) return null
            if (url == lastUrl && now - lastFireAt < sameUrlCooldownMs) return null
            lastFireAt = now
            lastUrl = url
        }
        return CapturedStream(url, buildHeaders(request, url, pageUrl, userAgent), kind, subtitles = subtitlesFor(pageUrl))
    }

    fun suspend() {
        suspended = true
    }

    /**
     * Reanuda. Solo al volver del reproductor (estaba suspendido) abre una ventana de gracia: la web
     * suele re-pedir el manifiesto y no tiene que reabrir el reproductor. Al abrir un sitio no hay
     * gracia: el primer manifiesto (el master) tiene que capturarse.
     */
    fun resume() {
        synchronized(this) {
            if (!suspended) return
            suspended = false
            val now = SystemClock.elapsedRealtime()
            lastFireAt = now
            lastSeenAt = now
        }
    }

    private fun buildHeaders(
        request: WebResourceRequest,
        url: String,
        pageUrl: String?,
        userAgent: String,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        request.requestHeaders.forEach { (name, value) ->
            if (name.lowercase() !in DROPPED_HEADERS && value.isNotBlank()) out[name] = value
        }
        if (header(out, "User-Agent") == null) out["User-Agent"] = userAgent
        if (header(out, "Referer") == null) {
            (lastFrameUrl ?: pageUrl)?.let { out["Referer"] = it }
        }
        if (header(out, "Origin") == null) {
            header(out, "Referer")?.let(::originOf)?.let { out["Origin"] = it }
        }
        // El WebView no incluye Cookie en requestHeaders: se toma del CookieManager compartido.
        runCatching { CookieManager.getInstance().getCookie(url) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { out["Cookie"] = it }
        return out
    }

    companion object {
        private const val MAX_SUBTITLES = 40
        private const val MAX_OFFERED = 12

        private fun pageKey(url: String?): String = url.orEmpty().substringBefore('#')

        private val SUBTITLE_EXT = mapOf(
            "vtt" to "text/vtt",
            "webvtt" to "text/vtt",
            "srt" to "application/x-subrip",
            "ass" to "text/x-ssa",
            "ssa" to "text/x-ssa",
        )

        /** MIME de un archivo de subtítulos por su extensión (en el path o en un parámetro, para proxies). */
        fun detectSubtitleMime(uri: Uri): String? {
            fun ofPath(path: String): String? = SUBTITLE_EXT[path.substringAfterLast('.', "").lowercase()]
            ofPath(uri.path.orEmpty())?.let { return it }
            val query = uri.encodedQuery ?: return null
            if (SUBTITLE_EXT.keys.none { query.contains(".$it", ignoreCase = true) }) return null
            return runCatching {
                uri.queryParameterNames.firstNotNullOfOrNull { name ->
                    uri.getQueryParameter(name)?.let { ofPath(Uri.parse(it).path.orEmpty()) }
                }
            }.getOrNull()
        }

        private val LANGUAGE_WORDS = mapOf(
            "english" to "en", "spanish" to "es", "espanol" to "es", "castellano" to "es",
            "latino" to "es-419", "latinoamericano" to "es-419", "portuguese" to "pt", "brazilian" to "pt-BR",
            "french" to "fr", "german" to "de", "italian" to "it", "arabic" to "ar", "hindi" to "hi",
            "russian" to "ru", "japanese" to "ja", "korean" to "ko", "chinese" to "zh", "turkish" to "tr",
            "dutch" to "nl", "polish" to "pl", "indonesian" to "id", "vietnamese" to "vi", "thai" to "th",
        )
        private val LANGUAGE_CODES = mapOf(
            "en" to "en", "eng" to "en", "es" to "es", "spa" to "es", "esp" to "es", "lat" to "es-419",
            "pt" to "pt", "por" to "pt", "ptbr" to "pt-BR", "fr" to "fr", "fre" to "fr", "fra" to "fr",
            "de" to "de", "ger" to "de", "deu" to "de", "it" to "it", "ita" to "it", "ar" to "ar", "ara" to "ar",
            "hi" to "hi", "hin" to "hi", "ru" to "ru", "rus" to "ru", "ja" to "ja", "jpn" to "ja",
            "ko" to "ko", "kor" to "ko", "zh" to "zh", "chi" to "zh", "zho" to "zh", "tr" to "tr", "tur" to "tr",
            "nl" to "nl", "dut" to "nl", "pl" to "pl", "pol" to "pl",
        )

        /** Idioma por el nombre del archivo o la URL (`/es/`, `_spa.srt`, `lang=en`, `english.vtt`...). */
        fun guessLanguage(url: String): String? {
            val tokens = Uri.decode(url).lowercase(Locale.ROOT)
                .replace("pt-br", "ptbr").replace("pt_br", "ptbr")
                .split(Regex("[^a-z\\u00f1]+")).filter { it.isNotEmpty() }
            // Del final hacia atrás: el nombre del archivo pesa más que el dominio.
            for (t in tokens.asReversed()) {
                LANGUAGE_WORDS.entries.firstOrNull { t.startsWith(it.key) }?.let { return it.value }
            }
            for (t in tokens.asReversed().drop(1)) { // drop(1): la extensión
                LANGUAGE_CODES[t]?.let { return it }
            }
            return null
        }

        private fun languageLabel(language: String?): String? = language?.let {
            Locale.forLanguageTag(it).getDisplayName(Locale.getDefault())
                .replaceFirstChar { c -> c.titlecase(Locale.getDefault()) }
        }

        private val DROPPED_HEADERS = setOf(
            "range", "host", "content-length", "accept-encoding", "connection",
            "if-none-match", "if-modified-since", "cookie",
        )

        /** `.m3u8` / `.mpd` al final del path (ignora query), o como valor de un parámetro (proxies). */
        fun detectKind(uri: Uri): StreamKind? {
            val path = uri.path.orEmpty().lowercase()
            kindOfPath(path)?.let { return it }
            val query = uri.encodedQuery ?: return null
            if (!query.contains("m3u8", true) && !query.contains("mpd", true)) return null
            return runCatching {
                uri.queryParameterNames.firstNotNullOfOrNull { name ->
                    uri.getQueryParameter(name)?.let { value ->
                        kindOfPath(Uri.parse(value).path.orEmpty().lowercase())
                    }
                }
            }.getOrNull()
        }

        private fun kindOfPath(path: String): StreamKind? = when {
            path.endsWith(".m3u8") -> StreamKind.HLS
            path.endsWith(".mpd") -> StreamKind.DASH
            else -> null
        }

        private fun header(headers: Map<String, String>, name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        private fun originOf(url: String): String? = runCatching {
            val uri = Uri.parse(url)
            val scheme = uri.scheme ?: return null
            val host = uri.host ?: return null
            if (uri.port > 0) "$scheme://$host:${uri.port}" else "$scheme://$host"
        }.getOrNull()
    }
}
