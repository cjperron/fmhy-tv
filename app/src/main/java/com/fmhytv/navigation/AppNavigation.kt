package com.fmhytv.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.fmhytv.ui.browser.CapturedSubtitle
import com.fmhytv.ui.browser.StreamKind
import com.fmhytv.ui.browser.WebViewScreen
import com.fmhytv.ui.directory.DirectoryScreen
import com.fmhytv.ui.player.PlayerScreen
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
object DirectoryRoute

/** Resultado del reproductor hacia el navegador: URL del stream que hay que reproducir en la web. */
private const val PLAY_IN_WEB_KEY = "playInWeb"

@Serializable
data class BrowserRoute(val url: String, val title: String)

@Serializable
data class PlayerRoute(
    val streamUrl: String,
    val headersJson: String,
    val kind: String,
    val title: String,
    val subtitlesJson: String = "[]",
)

/** Serializa las cabeceras y subtítulos capturados para pasarlos como argumentos de navegación. */
object HeadersCodec {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(headers: Map<String, String>): String = json.encodeToString(headers)
    fun decode(raw: String): Map<String, String> =
        runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
    fun encodeSubtitles(subtitles: List<CapturedSubtitle>): String = json.encodeToString(subtitles)
    fun decodeSubtitles(raw: String): List<CapturedSubtitle> =
        runCatching { json.decodeFromString<List<CapturedSubtitle>>(raw) }.getOrDefault(emptyList())
}

private fun NavBackStackEntry.isResumed() = lifecycle.currentState == Lifecycle.State.RESUMED

@Composable
fun FmhyTvApp(initialUrl: String? = null) {
    val nav = rememberNavController()

    if (initialUrl != null) {
        LaunchedEffect(Unit) {
            nav.navigate(BrowserRoute(url = initialUrl, title = Uri.parse(initialUrl).host ?: initialUrl))
        }
    }

    NavHost(
        navController = nav,
        startDestination = DirectoryRoute,
        enterTransition = { fadeIn(tween(220)) },
        exitTransition = { fadeOut(tween(160)) },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = { fadeOut(tween(160)) },
    ) {
        composable<DirectoryRoute> { entry ->
            DirectoryScreen(
                onOpenSite = { title, url ->
                    if (entry.isResumed()) nav.navigate(BrowserRoute(url = url, title = title))
                },
            )
        }

        composable<BrowserRoute> { entry ->
            val route = entry.toRoute<BrowserRoute>()
            val playInWeb by entry.savedStateHandle.getStateFlow<String?>(PLAY_IN_WEB_KEY, null)
                .collectAsStateWithLifecycle()
            WebViewScreen(
                playInWebRequest = playInWeb,
                onPlayInWebHandled = { entry.savedStateHandle[PLAY_IN_WEB_KEY] = null },
                url = route.url,
                onExit = { if (entry.isResumed()) nav.popBackStack() },
                onStreamCaptured = { stream ->
                    // El guard evita navegar dos veces si el sniffer dispara durante la transición.
                    if (entry.isResumed()) {
                        nav.navigate(
                            PlayerRoute(
                                streamUrl = stream.url,
                                headersJson = HeadersCodec.encode(stream.headers),
                                kind = stream.kind.name,
                                title = route.title,
                                subtitlesJson = HeadersCodec.encodeSubtitles(stream.subtitles),
                            ),
                        )
                    }
                },
            )
        }

        composable<PlayerRoute> { entry ->
            val route = entry.toRoute<PlayerRoute>()
            PlayerScreen(
                streamUrl = route.streamUrl,
                headers = HeadersCodec.decode(route.headersJson),
                kind = runCatching { StreamKind.valueOf(route.kind) }.getOrDefault(StreamKind.HLS),
                title = route.title,
                subtitles = HeadersCodec.decodeSubtitles(route.subtitlesJson),
                onExit = { playInWeb ->
                    if (entry.isResumed()) {
                        if (playInWeb) nav.previousBackStackEntry?.savedStateHandle?.set(PLAY_IN_WEB_KEY, route.streamUrl)
                        nav.popBackStack()
                    }
                },
            )
        }
    }
}
