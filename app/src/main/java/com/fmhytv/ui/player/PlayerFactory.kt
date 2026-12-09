package com.fmhytv.ui.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import android.net.Uri
import com.fmhytv.BuildConfig
import com.fmhytv.ui.browser.CapturedSubtitle
import com.fmhytv.ui.browser.StreamKind
import okhttp3.OkHttpClient

object PlayerFactory {

    /** Cabeceras que OkHttp/ExoPlayer gestionan por su cuenta y no deben forzarse. */
    private val SKIPPED_HEADERS = setOf(
        "user-agent", "range", "host", "content-length", "accept-encoding", "connection",
    )

    /** Prefijo del id de los subtítulos externos (los del sitio, no los del manifiesto). */
    const val EXTERNAL_SUBTITLE_ID = "ext:"

    /**
     * Crea un ExoPlayer que replica las cabeceras capturadas en el WebView (Referer, Origin,
     * User-Agent, Cookie...) en TODAS las peticiones: manifiesto, variantes, segmentos y claves.
     * Los [subtitles] externos se suman como pistas de texto, cada uno con sus propias cabeceras.
     */
    @OptIn(UnstableApi::class)
    fun create(
        context: Context,
        client: OkHttpClient,
        streamUrl: String,
        headers: Map<String, String>,
        kind: StreamKind,
        subtitles: List<CapturedSubtitle> = emptyList(),
        preferredTextLanguage: String? = null,
    ): ExoPlayer {
        val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        val requestHeaders = headers.filterKeys { it.lowercase() !in SKIPPED_HEADERS }
        if (BuildConfig.DEBUG) Log.d("Player", "$kind $streamUrl headers=${requestHeaders.keys} subs=${subtitles.size}")

        val httpFactory = OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(requestHeaders)

        // Cada subtítulo externo viaja con las cabeceras con las que lo pidió la página.
        val subtitleHeaders = subtitles.associate { it.url to it.headers.filterKeys { k -> k.lowercase() !in SKIPPED_HEADERS } }
        val resolving = ResolvingDataSource.Factory(httpFactory) { spec ->
            subtitleHeaders[spec.uri.toString()]?.let { spec.withAdditionalHeaders(it) } ?: spec
        }
        val dataSourceFactory = DefaultDataSource.Factory(context, resolving)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val mediaItem = MediaItem.Builder()
            .setUri(streamUrl)
            .setMimeType(
                when (kind) {
                    StreamKind.HLS -> MimeTypes.APPLICATION_M3U8
                    StreamKind.DASH -> MimeTypes.APPLICATION_MPD
                },
            )
            .setSubtitleConfigurations(
                subtitles.mapIndexed { i, sub ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setId("$EXTERNAL_SUBTITLE_ID$i")
                        .setMimeType(sub.mimeType)
                        .setLanguage(sub.language)
                        .setLabel(sub.label)
                        .build()
                },
            )
            .build()

        // Con un idioma de subtítulos recordado, ExoPlayer elige solo esa pista si existe.
        val trackSelector = DefaultTrackSelector(context).apply {
            if (preferredTextLanguage != null) {
                setParameters(buildUponParameters().setPreferredTextLanguage(preferredTextLanguage))
            }
        }

        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .apply {
                setMediaItem(mediaItem)
                playWhenReady = true
                prepare()
            }
    }
}
