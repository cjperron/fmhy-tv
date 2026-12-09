package com.fmhytv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fmhytv.ui.theme.FmhyColors
import java.util.Locale

private sealed interface TrackRow {
    data class Header(val title: String) : TrackRow
    data class Option(
        val id: String,
        val label: String,
        val detail: String?,
        val selected: Boolean,
        val apply: (Player) -> Unit,
    ) : TrackRow
}

/**
 * Selector de pistas (audio, subtítulos, calidad de video) usando `TrackSelectionParameters`,
 * la API de selección de pistas de Media3 (aplica sobre el DefaultTrackSelector del ExoPlayer).
 *
 * [failedText]: pistas de texto que no se pudieron descargar (se marcan "no disponible").
 * [onTextChosen]: idioma elegido (`null` = desactivados), para recordarlo en la próxima película.
 * [onUseSitePlayer]: volver al reproductor de la web, que puede traer sus propios subtítulos.
 */
@Composable
fun TrackSelectionPanel(
    player: Player,
    tracks: Tracks,
    failedText: Set<String>,
    onTextChosen: (String?) -> Unit,
    onUseSitePlayer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val rows = remember(tracks, player.trackSelectionParameters, failedText) {
        buildRows(tracks, player.trackSelectionParameters, failedText, onTextChosen, onUseSitePlayer)
    }
    val firstOption = rows.indexOfFirst { it is TrackRow.Option }
    val firstFocus = remember { FocusRequester() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f)),
    ) {
        LazyColumn(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(460.dp)
                .background(Color(0xF2101820)),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(rows, key = { index, row -> if (row is TrackRow.Option) row.id else "h$index" }) { index, row ->
                when (row) {
                    is TrackRow.Header -> Text(
                        text = row.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = FmhyColors.Cyan,
                        modifier = Modifier.padding(top = if (index == 0) 0.dp else 18.dp, bottom = 6.dp),
                    )
                    is TrackRow.Option -> {
                        val detail = row.detail
                        ListItem(
                            selected = row.selected,
                            onClick = {
                                row.apply(player)
                                onDismiss()
                            },
                            headlineContent = { Text(row.label) },
                            supportingContent = if (detail != null) {
                                { Text(detail) }
                            } else {
                                null
                            },
                            trailingContent = if (row.selected) {
                                { Text("✓", color = FmhyColors.Cyan) }
                            } else {
                                null
                            },
                            modifier = if (index == firstOption) Modifier.focusRequester(firstFocus) else Modifier,
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }
}

private fun buildRows(
    tracks: Tracks,
    params: TrackSelectionParameters,
    failedText: Set<String>,
    onTextChosen: (String?) -> Unit,
    onUseSitePlayer: () -> Unit,
): List<TrackRow> {
    val rows = mutableListOf<TrackRow>()
    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }

    // --- Audio
    rows += TrackRow.Header("Audio")
    var audioCount = 0
    audio.forEachIndexed { gi, group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            audioCount++
            rows += TrackRow.Option(
                id = "a-$gi-$i",
                label = describeLanguage(format) ?: "Pista ${audioCount}",
                detail = listOfNotNull(
                    format.channelCount.takeIf { it != Format.NO_VALUE }?.let { "${it}ch" },
                    format.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
                    format.codecs,
                ).joinToString(" · ").ifBlank { null },
                selected = group.isTrackSelected(i),
            ) { player ->
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                    .build()
            }
        }
    }
    if (audioCount == 0) {
        rows += TrackRow.Option("a-none", "Pista única", null, selected = true) { }
    }

    // --- Subtítulos
    rows += TrackRow.Header("Subtítulos")
    val textDisabled = C.TRACK_TYPE_TEXT in params.disabledTrackTypes || text.none { it.isSelected }
    rows += TrackRow.Option("t-off", "Desactivados", null, selected = textDisabled) { player ->
        onTextChosen(null)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }
    text.forEachIndexed { gi, group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val external = format.id?.contains(PlayerFactory.EXTERNAL_SUBTITLE_ID) == true
            val failed = textTrackKey(format) in failedText
            rows += TrackRow.Option(
                id = "t-$gi-$i",
                label = describeLanguage(format) ?: "Subtítulo ${i + 1}",
                detail = when {
                    failed -> "No disponible: el servidor no lo tiene"
                    external -> "Del reproductor del sitio"
                    else -> "Del stream"
                },
                selected = !textDisabled && group.isTrackSelected(i),
            ) { player ->
                onTextChosen(format.language?.takeIf { it != C.LANGUAGE_UNDETERMINED })
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                    .build()
            }
        }
    }
    rows += TrackRow.Option(
        id = "t-web",
        label = "Usar el reproductor del sitio",
        detail = "Para sus propios subtítulos: vuelve a la web",
        selected = false,
    ) { onUseSitePlayer() }

    // --- Calidad de video
    rows += TrackRow.Header("Calidad de video")
    val videoAuto = video.none { params.overrides.containsKey(it.mediaTrackGroup) }
    rows += TrackRow.Option("v-auto", "Automática (adaptativa)", null, selected = videoAuto) { player ->
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()
    }
    video.forEachIndexed { gi, group ->
        val indices = (0 until group.length)
            .filter { group.isTrackSupported(it) }
            .sortedByDescending { group.getTrackFormat(it).height }
        for (i in indices) {
            val format = group.getTrackFormat(i)
            rows += TrackRow.Option(
                id = "v-$gi-$i",
                label = if (format.height > 0) "${format.height}p" else "Variante ${i + 1}",
                detail = listOfNotNull(
                    format.bitrate.takeIf { it > 0 }?.let { "%.1f Mbps".format(Locale.ROOT, it / 1_000_000f) },
                    format.frameRate.takeIf { it > 0 }?.let { "${it.toInt()} fps" },
                    format.codecs,
                ).joinToString(" · ").ifBlank { null },
                selected = !videoAuto && group.isTrackSelected(i),
            ) { player ->
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                    .build()
            }
        }
    }
    return rows
}

private fun describeLanguage(format: Format): String? {
    val language = format.language
        ?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
        ?.let { Locale.forLanguageTag(it).getDisplayName(Locale.getDefault()) }
        ?.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    return listOfNotNull(format.label, language).distinct().joinToString(" · ").ifBlank { null }
}
