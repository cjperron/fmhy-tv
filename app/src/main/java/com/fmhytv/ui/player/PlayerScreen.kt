package com.fmhytv.ui.player

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fmhytv.appContainer
import com.fmhytv.ui.browser.CapturedSubtitle
import com.fmhytv.ui.browser.StreamKind
import com.fmhytv.ui.theme.FmhyColors
import kotlinx.coroutines.delay
import java.util.Locale

private const val CONTROLS_TIMEOUT_MS = 3_000L
private const val WEB_FALLBACK_DELAY_MS = 1_500L

/**
 * Errores que reintentar no arregla: el contenido llega en un formato que ExoPlayer no entiende
 * (p. ej. segmentos ofuscados que solo descifra el reproductor JS del sitio). Se vuelve a la web.
 */
private val WEB_FALLBACK_CODES = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

/** Libera el ExoPlayer una sola vez (ATRÁS y onDispose pueden coincidir). */
private class PlayerReleaser(val player: ExoPlayer) {
    private var released = false
    fun release() {
        if (!released) {
            released = true
            player.release()
        }
    }
}

/**
 * Reproductor nativo a pantalla completa.
 *
 * Controles con el control remoto:
 * - OK / PLAY_PAUSE: reproducir/pausar (+ overlay de progreso 3 s)
 * - IZQUIERDA / DERECHA: -10 s / +10 s
 * - ARRIBA: mostrar controles · ABAJO: selector de pistas (audio, subtítulos, calidad)
 * - ATRÁS: libera el reproductor y vuelve al sitio web
 *
 * [onExit] recibe `playInWeb = true` cuando el reproductor nativo falló: el sitio reanuda su propio
 * reproductor y no se vuelve a capturar ese host.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    streamUrl: String,
    headers: Map<String, String>,
    kind: StreamKind,
    title: String,
    subtitles: List<CapturedSubtitle> = emptyList(),
    onExit: (playInWeb: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val container = context.appContainer
    val prefs = remember { PlayerPrefs(context) }
    val releaser = remember(streamUrl) {
        PlayerReleaser(
            PlayerFactory.create(
                context, container.httpClient, streamUrl, headers, kind,
                subtitles = subtitles,
                preferredTextLanguage = prefs.textLanguage,
            ),
        )
    }
    val player = releaser.player
    val ui = rememberPlaybackUiState(player)
    val currentOnExit by rememberUpdatedState(onExit)

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var showTracks by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }

    fun poke() {
        controlsVisible = true
        interaction++
    }

    fun exit(playInWeb: Boolean = ui.error != null) {
        releaser.release()
        currentOnExit(playInWeb)
    }

    val fallbackToWeb = ui.error?.errorCode in WEB_FALLBACK_CODES
    LaunchedEffect(fallbackToWeb) {
        if (fallbackToWeb) {
            delay(WEB_FALLBACK_DELAY_MS)
            exit(playInWeb = true)
        }
    }

    DisposableEffect(releaser) {
        onDispose { releaser.release() }
    }

    // Pausa si la app pasa a segundo plano (botón HOME).
    LifecycleStartEffect(player) {
        onStopOrDispose { player.pause() }
    }

    // Oculta el overlay a los 3 s de la última interacción mientras se reproduce.
    LaunchedEffect(interaction, ui.isPlaying, showTracks) {
        if (ui.isPlaying && !showTracks) {
            delay(CONTROLS_TIMEOUT_MS)
            controlsVisible = false
        } else {
            controlsVisible = true
        }
    }

    BackHandler {
        if (showTracks) showTracks = false else exit()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                if (showTracks) return@onPreviewKeyEvent false
                val handled = when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.MediaPlayPause,
                    Key.MediaPlay, Key.MediaPause, Key.DirectionLeft, Key.MediaRewind,
                    Key.DirectionRight, Key.MediaFastForward, Key.DirectionUp, Key.DirectionDown,
                    Key.MediaStop,
                    -> true
                    else -> false
                }
                if (!handled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent handled

                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.MediaPlayPause -> {
                        if (ui.error != null) {
                            player.prepare()
                            player.play()
                        } else {
                            togglePlayPause(player)
                        }
                        poke()
                    }
                    Key.MediaPlay -> { player.play(); poke() }
                    Key.MediaPause -> { player.pause(); poke() }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        if (player.isCurrentMediaItemSeekable) player.seekBack()
                        poke()
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        if (player.isCurrentMediaItemSeekable) player.seekForward()
                        poke()
                    }
                    Key.DirectionUp -> poke()
                    Key.DirectionDown -> {
                        showTracks = true
                        poke()
                    }
                    Key.MediaStop -> exit()
                }
                true
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    keepScreenOn = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    this.player = player
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        ControlsOverlay(title = title, ui = ui, visible = controlsVisible && ui.error == null)

        ui.error?.let { error ->
            ErrorOverlay(
                fallingBackToWeb = fallbackToWeb,
                code = error.errorCodeName,
                message = generateSequence<Throwable>(error) { it.cause }
                    .mapNotNull { it.message }
                    .lastOrNull()
                    .orEmpty(),
            )
        }

        if (showTracks) {
            TrackSelectionPanel(
                player = player,
                tracks = ui.tracks,
                failedText = ui.failedText,
                onTextChosen = { prefs.textLanguage = it },
                onUseSitePlayer = { exit(playInWeb = true) },
                onDismiss = { showTracks = false },
            )
        }

        ui.notice?.let { NoticeBanner(it, Modifier.align(Alignment.TopCenter)) }
    }

    // Recupera el foco raíz al entrar y al cerrar el panel de pistas.
    LaunchedEffect(showTracks) {
        if (!showTracks) {
            withFrameNanos { }
            runCatching { rootFocus.requestFocus() }
        }
    }
}

private fun togglePlayPause(player: Player) {
    if (player.isPlaying) {
        player.pause()
    } else {
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }
}

@Composable
private fun ControlsOverlay(title: String, ui: PlaybackUiState, visible: Boolean) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)))
                    .padding(horizontal = 48.dp, vertical = 32.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!ui.isPlaying && ui.playbackState == Player.STATE_READY) {
                Text(
                    text = "❚❚",
                    fontSize = 72.sp,
                    color = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                    .padding(horizontal = 48.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProgressBar(ui)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatTime(ui.positionMs), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.weight(1f))
                    if (ui.isLive) {
                        Text(
                            text = "● EN VIVO",
                            color = FmhyColors.Danger,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    } else {
                        Text(formatTime(ui.durationMs), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
                Text(
                    text = "OK reproducir/pausa · ◀ ▶ 10 s · ▲ controles · ▼ audio, subtítulos y calidad · ATRÁS volver al sitio",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun ProgressBar(ui: PlaybackUiState) {
    val duration = ui.durationMs
    val played = if (duration > 0) (ui.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val buffered = if (duration > 0) (ui.bufferedMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color.White.copy(alpha = 0.2f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(buffered)
                .fillMaxHeight()
                .background(Color.White.copy(alpha = 0.35f)),
        )
        Box(
            Modifier
                .fillMaxWidth(if (ui.isLive && !ui.isSeekable) 1f else played)
                .fillMaxHeight()
                .background(FmhyColors.Cyan),
        )
    }
}

@Composable
private fun NoticeBanner(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = Color.White,
        modifier = modifier
            .padding(top = 32.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE0101820))
            .padding(horizontal = 22.dp, vertical = 12.dp),
    )
}

@Composable
private fun ErrorOverlay(fallingBackToWeb: Boolean, code: String, message: String) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.75f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("No se pudo reproducir el stream", style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Text(code, style = MaterialTheme.typography.titleSmall, color = FmhyColors.Danger)
            if (message.isNotBlank()) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                if (fallingBackToWeb) {
                    "El reproductor nativo no entiende este formato: volviendo al reproductor de la web…"
                } else {
                    "OK reintentar · ATRÁS reproducir en la web (un 403 suele indicar token caducado o cabeceras rechazadas)"
                },
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.6f),
            )
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}
