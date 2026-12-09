package com.fmhytv.ui.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fmhytv.ui.theme.FmhyColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val HINT_MS = 5_000L

/** Contorno de la flecha en dp, con la punta en (0, 0). */
private val ARROW = listOf(0f to 0f, 0f to 21f, 5f to 16.5f, 8.6f to 24.6f, 12f to 23.1f, 8.5f to 15.3f, 15f to 15.3f)
private const val ARROW_SCALE = 1.6f

/**
 * Capa del cursor de emergencia, encima del WebView. La posición se lee solo al dibujar: mover el
 * puntero no recompone la pantalla.
 */
@Composable
fun CursorLayer(positionFlow: StateFlow<CursorPosition?>, modifier: Modifier = Modifier) {
    val position = positionFlow.collectAsStateWithLifecycle()
    val active by remember { derivedStateOf { position.value != null } }

    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val p = position.value ?: return@Canvas
            drawPointer(Offset(p.x, p.y))
        }
        CursorHint(active, Modifier.align(Alignment.TopCenter))
    }
}

private fun DrawScope.drawPointer(tip: Offset) {
    val unit = 1.dp.toPx() * ARROW_SCALE
    val path = Path().apply {
        ARROW.forEachIndexed { i, (x, y) ->
            if (i == 0) moveTo(tip.x + x * unit, tip.y + y * unit) else lineTo(tip.x + x * unit, tip.y + y * unit)
        }
        close()
    }
    // Halo para encontrarlo rápido a 3 metros, sombra, relleno blanco y borde negro: se ve en cualquier fondo.
    drawCircle(FmhyColors.Cyan.copy(alpha = 0.22f), radius = 22.dp.toPx(), center = tip)
    translate(2.dp.toPx(), 2.dp.toPx()) { drawPath(path, Color.Black.copy(alpha = 0.35f)) }
    drawPath(path, Color.White)
    drawPath(path, Color.Black, style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round))
}

@Composable
private fun CursorHint(active: Boolean, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        visible = active
        if (active) {
            delay(HINT_MS)
            visible = false
        }
    }
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            text = "Modo cursor · ◀ ▲ ▼ ▶ mover · OK clic · ATRÁS o mantener OK: volver a seleccionar",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            modifier = Modifier
                .padding(top = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xE0101820))
                .padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}
