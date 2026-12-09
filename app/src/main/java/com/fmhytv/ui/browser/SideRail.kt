package com.fmhytv.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.fmhytv.ui.theme.FmhyColors

private data class RailItem(val icon: String, val label: String, val onClick: () -> Unit)

/**
 * Panel lateral de herramientas, "a la derecha de todo": siempre visible y discreto en el borde,
 * se llega con ▶ cuando la página ya no tiene nada más a la derecha. No depende de mantener OK
 * (en una TV lenta el OK mantenido se confundía con un clic).
 *
 * ▲ ▼ recorren las opciones · OK elige · ◀ o ATRÁS vuelven a la página.
 */
@Composable
fun SideRail(
    open: Boolean,
    liteMode: Boolean,
    onCursor: () -> Unit,
    onSearch: () -> Unit,
    onToggleLite: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = listOf(
        RailItem("🔍", "Buscar en el sitio", onSearch),
        RailItem("🖱", "Cursor", onCursor),
        RailItem("✨", if (liteMode) "Efectos: livianos" else "Efectos: completos", onToggleLite),
    )
    val requesters = remember { List(items.size) { FocusRequester() } }
    var focused by remember { mutableIntStateOf(0) }

    LaunchedEffect(open) {
        if (open) {
            focused = 0
            withFrameNanos { }
            runCatching { requesters[0].requestFocus() }
        }
    }

    Column(
        modifier = modifier
            .padding(end = 14.dp)
            .alpha(if (open) 1f else 0.6f)
            .onPreviewKeyEvent { event ->
                if (!open) return@onPreviewKeyEvent false
                val down = event.type == KeyEventType.KeyDown
                when (event.key) {
                    Key.DirectionLeft -> { if (down) onClose(); true }
                    Key.DirectionRight -> true
                    Key.DirectionUp, Key.DirectionDown -> {
                        if (down) {
                            val step = if (event.key == Key.DirectionUp) -1 else 1
                            val next = (focused + step + items.size) % items.size
                            runCatching { requesters[next].requestFocus() }
                        }
                        true
                    }
                    else -> false
                }
            },
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(if (open) 14.dp else 10.dp),
    ) {
        items.forEachIndexed { i, item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (open) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (focused == i) Color(0xF0101820) else Color(0xB0101820))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                Surface(
                    onClick = item.onClick,
                    shape = ClickableSurfaceDefaults.shape(CircleShape),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = Color(0xC0101820),
                        focusedContainerColor = FmhyColors.Cyan,
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                    modifier = Modifier
                        .size(if (open) 52.dp else 38.dp)
                        .focusRequester(requesters[i])
                        .focusProperties { canFocus = open }
                        .onFocusChanged { if (it.isFocused) focused = i },
                ) {
                    Box(Modifier.size(if (open) 52.dp else 38.dp), contentAlignment = Alignment.Center) {
                        Text(item.icon, fontSize = if (open) 22.sp else 16.sp)
                    }
                }
            }
        }
    }
}
