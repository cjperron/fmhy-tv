package com.fmhytv.ui.browser

import android.os.SystemClock
import android.webkit.WebResourceRequest
import com.fmhytv.adblock.AdBlockEngine
import java.util.concurrent.ConcurrentHashMap

/**
 * Decide qué navegaciones de frame principal se permiten (anti pop-under / redirect).
 *
 * Se permite si:
 * 1. Es un subframe (los iframes de reproductores; el adblock ya filtró los de anuncios).
 * 2. El dominio base está en la lista de confianza (el sitio abierto desde FMHY y los dominios a
 *    los que el usuario navegó explícitamente).
 * 3. Coincide con una "intención" reciente del usuario: el JS de navegación espacial avisa del
 *    `href` del enlace sobre el que se pulsó OK.
 * 4. Es un redirect HTTP poco después de una navegación iniciada por el usuario (cambios de dominio).
 * 5. Va a un host de reproductor embebido conocido y la navegación tiene gesto de usuario.
 *
 * Todo lo demás (window.location = "https://anuncio...", esquemas intent://, market://) se bloquea.
 */
class NavigationPolicy(private val adBlocker: AdBlockEngine) {

    data class Decision(val allowed: Boolean, val host: String, val reason: String)

    private val trusted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile private var intentHost: String? = null
    @Volatile private var intentAt = 0L
    @Volatile private var lastUserNavigationAt = 0L

    /** Navegación iniciada por la app o el usuario (carga inicial, elección de espejo). */
    fun trustUserNavigation(url: String) {
        hostOf(url)?.let { trusted += DomainUtils.baseDomain(it) }
        lastUserNavigationAt = SystemClock.elapsedRealtime()
    }

    /** Llamado desde el puente JS cuando el usuario pulsa OK sobre un enlace. */
    fun registerUserIntent(url: String) {
        intentHost = hostOf(url) ?: return
        intentAt = SystemClock.elapsedRealtime()
    }

    fun evaluate(request: WebResourceRequest): Decision {
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase().orEmpty()

        when (scheme) {
            "http", "https" -> Unit
            "about", "blob" -> return Decision(true, host, "local")
            else -> return Decision(false, scheme ?: "?", "scheme")
        }
        if (host.isEmpty()) return Decision(false, "?", "no-host")
        if (adBlocker.isBlockedHost(host)) return Decision(false, host, "adblock")
        if (!request.isForMainFrame) return Decision(true, host, "subframe")

        val now = SystemClock.elapsedRealtime()
        val base = DomainUtils.baseDomain(host)

        if (base in trusted) return Decision(true, host, "trusted")

        val intent = intentHost
        if (intent != null && now - intentAt < INTENT_WINDOW_MS &&
            (intent == host || DomainUtils.baseDomain(intent) == base)
        ) {
            trusted += base
            lastUserNavigationAt = now
            return Decision(true, host, "user-intent")
        }

        if (request.isRedirect && now - lastUserNavigationAt < REDIRECT_WINDOW_MS) {
            trusted += base
            return Decision(true, host, "redirect")
        }

        if (request.hasGesture() && base in KNOWN_EMBED_DOMAINS) return Decision(true, host, "embed")

        return Decision(false, host, "foreign")
    }

    private fun hostOf(url: String): String? =
        runCatching { android.net.Uri.parse(url).host?.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() }

    companion object {
        private const val INTENT_WINDOW_MS = 4_000L
        private const val REDIRECT_WINDOW_MS = 8_000L

        /** Reproductores/hosts de video embebidos habituales en sitios de streaming. */
        val KNOWN_EMBED_DOMAINS = setOf(
            "vidsrc.to", "vidsrc.me", "vidsrc.net", "vidsrc.xyz", "vidsrc.cc", "vidsrc.icu",
            "vidlink.pro", "videasy.net", "vidfast.pro", "2embed.cc", "2embed.skin", "embed.su",
            "autoembed.cc", "multiembed.mov", "moviesapi.club", "smashystream.com",
            "filemoon.sx", "streamtape.com", "doodstream.com", "dood.watch", "mixdrop.co",
            "voe.sx", "streamwish.to", "megacloud.tv", "rabbitstream.net",
            "youtube.com", "youtube-nocookie.com", "vimeo.com", "dailymotion.com", "ok.ru", "vk.com",
        )
    }
}

object DomainUtils {
    /** Sufijos de dos niveles más comunes (no es la Public Suffix List completa, a propósito). */
    private val MULTI_LABEL_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au", "co.nz",
        "com.br", "com.ar", "com.mx", "com.co", "com.pe", "com.ve", "com.uy", "com.ec",
        "co.jp", "co.kr", "co.in", "co.za", "com.tr", "com.cn", "com.tw", "com.hk", "com.sg",
        // Hosting gratuito: cada subdominio es un sitio distinto
        "pages.dev", "github.io", "netlify.app", "vercel.app", "workers.dev", "web.app",
        "firebaseapp.com", "herokuapp.com", "blogspot.com", "glitch.me", "onrender.com", "dpdns.org",
    )

    fun baseDomain(host: String): String {
        val labels = host.lowercase().trimEnd('.').split('.')
        if (labels.size <= 2) return labels.joinToString(".")
        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in MULTI_LABEL_SUFFIXES) labels.takeLast(3).joinToString(".") else lastTwo
    }
}
