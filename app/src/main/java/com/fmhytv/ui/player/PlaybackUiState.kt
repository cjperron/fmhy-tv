package com.fmhytv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import kotlinx.coroutines.delay
import java.io.IOException

/** Identidad estable de una pista de texto entre el error de carga y la lista de pistas. */
fun textTrackKey(format: Format): String = "${format.language}|${format.label}"

/** Estado observable del reproductor para la UI Compose. */
@Stable
class PlaybackUiState(private val player: Player) {
    var isPlaying by mutableStateOf(player.isPlaying)
        private set
    var playbackState by mutableIntStateOf(player.playbackState)
        private set
    var error by mutableStateOf<PlaybackException?>(null)
        private set
    var tracks by mutableStateOf(player.currentTracks)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var bufferedMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var isLive by mutableStateOf(false)
        private set
    var isSeekable by mutableStateOf(false)
        private set

    /** Pistas de texto cuya descarga falló (p. ej. 404: el manifiesto declara un .vtt que no existe). */
    var failedText by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Aviso corto para mostrar encima del video; [noticeId] cambia con cada aviso nuevo. */
    var notice by mutableStateOf<String?>(null)
        private set
    var noticeId by mutableIntStateOf(0)
        private set

    fun showNotice(text: String) {
        notice = text
        noticeId++
    }

    fun clearNotice() {
        notice = null
    }

    @OptIn(UnstableApi::class)
    val analytics = object : AnalyticsListener {
        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            if (wasCanceled || mediaLoadData.trackType != C.TRACK_TYPE_TEXT) return
            val format = mediaLoadData.trackFormat ?: return
            val key = textTrackKey(format)
            if (key in failedText) return
            failedText = failedText + key
            if (isSelectedText(key)) showNotice("Ese subtítulo no está disponible: el servidor no lo tiene")
        }

        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            if (mediaLoadData.trackType != C.TRACK_TYPE_TEXT) return
            val key = mediaLoadData.trackFormat?.let(::textTrackKey) ?: return
            if (key in failedText) failedText = failedText - key
        }
    }

    private fun isSelectedText(key: String): Boolean = tracks.groups.any { g ->
        g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) && textTrackKey(g.getTrackFormat(it)) == key }
    }

    val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@PlaybackUiState.isPlaying = isPlaying
        }

        override fun onPlaybackStateChanged(state: Int) {
            playbackState = state
            if (state == Player.STATE_READY) error = null
            refresh()
        }

        override fun onPlayerError(e: PlaybackException) {
            error = e
        }

        override fun onTracksChanged(tracks: Tracks) {
            this@PlaybackUiState.tracks = tracks
            // Elegida una pista que ya había fallado: avisar en vez de no mostrar nada.
            val selectedFailed = tracks.groups.any { g ->
                g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) && textTrackKey(g.getTrackFormat(it)) in failedText }
            }
            if (selectedFailed) showNotice("Ese subtítulo no está disponible: el servidor no lo tiene")
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            refresh()
        }
    }

    fun refresh() {
        positionMs = player.currentPosition.coerceAtLeast(0L)
        bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
        durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
        isLive = player.isCurrentMediaItemLive
        isSeekable = player.isCurrentMediaItemSeekable
    }
}

@OptIn(UnstableApi::class)
@Composable
fun rememberPlaybackUiState(player: Player): PlaybackUiState {
    val state = remember(player) { PlaybackUiState(player) }
    DisposableEffect(player) {
        player.addListener(state.listener)
        (player as? ExoPlayer)?.addAnalyticsListener(state.analytics)
        onDispose {
            player.removeListener(state.listener)
            (player as? ExoPlayer)?.removeAnalyticsListener(state.analytics)
        }
    }
    LaunchedEffect(state.noticeId) {
        if (state.notice != null) {
            delay(5_000)
            state.clearNotice()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            state.refresh()
            delay(500)
        }
    }
    return state
}
