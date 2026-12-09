package com.fmhytv.ui.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Posición del cursor en píxeles del WebView (origen arriba a la izquierda). */
data class CursorPosition(val x: Float, val y: Float)

/**
 * Cursor de emergencia: un puntero que se mueve con las flechas y hace clic con OK. Sirve en los
 * casos en los que la navegación espacial no llega (buscadores escondidos, menús raros...).
 *
 * Todo lo que hace son eventos nativos del sistema: mouse para el hover y la rueda, toque para el
 * clic. Por eso atraviesa iframes cross-origin y la página los recibe como reales (`isTrusted`).
 * Se dibuja como una capa nativa encima del WebView ([position]): la página no puede taparlo ni
 * borrarlo.
 */
class TvCursor(private val webView: WebView) {

    private val handler = Handler(Looper.getMainLooper())
    private val density = webView.resources.displayMetrics.density

    private val _position = MutableStateFlow<CursorPosition?>(null)

    /** `null` = modo seleccionar (el normal). */
    val position: StateFlow<CursorPosition?> = _position.asStateFlow()

    val active: Boolean get() = _position.value != null

    fun show(x: Float, y: Float) {
        _position.value = clamp(x, y)
        sendHover(MotionEvent.ACTION_HOVER_MOVE)
    }

    fun hide() {
        if (_position.value == null) return
        sendHover(MotionEvent.ACTION_HOVER_EXIT)
        _position.value = null
    }

    /**
     * Mueve el puntero según la flecha. Con la tecla mantenida acelera (el primer paso es corto,
     * para apuntar fino). Lo que no se puede mover porque está contra un borde se convierte en
     * scroll de rueda debajo del puntero: así baja la página o el contenedor que haya ahí.
     */
    fun move(keyCode: Int, repeatCount: Int) {
        val p = _position.value ?: return
        val step = (BASE_STEP_DP + repeatCount * ACCEL_DP).coerceAtMost(MAX_STEP_DP) * density
        var dx = 0f
        var dy = 0f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dx = -step
            KeyEvent.KEYCODE_DPAD_RIGHT -> dx = step
            KeyEvent.KEYCODE_DPAD_UP -> dy = -step
            KeyEvent.KEYCODE_DPAD_DOWN -> dy = step
            else -> return
        }
        val target = CursorPosition(p.x + dx, p.y + dy)
        val clamped = clamp(target.x, target.y)
        _position.value = clamped
        val overX = target.x - clamped.x
        val overY = target.y - clamped.y
        if (overX != 0f || overY != 0f) sendWheel(overX, overY)
        sendHover(MotionEvent.ACTION_HOVER_MOVE)
    }

    /** Clic: un toque nativo corto donde está el puntero. */
    fun tap() {
        val p = _position.value ?: return
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, time: Long) {
            val event = MotionEvent.obtain(downTime, time, action, p.x, p.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            webView.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, downTime)
        handler.postDelayed({ send(MotionEvent.ACTION_UP, SystemClock.uptimeMillis()) }, TAP_MS)
    }

    private fun clamp(x: Float, y: Float): CursorPosition {
        val maxX = (webView.width - 1).coerceAtLeast(0).toFloat()
        val maxY = (webView.height - 1).coerceAtLeast(0).toFloat()
        return CursorPosition(x.coerceIn(0f, maxX), y.coerceIn(0f, maxY))
    }

    /** Hover de mouse: la página recibe mousemove reales (menús que se abren al pasar, controles de video). */
    private fun sendHover(action: Int) {
        val p = _position.value ?: return
        dispatchMouse(action, p) { }
    }

    /** Una "muesca" de rueda por pulsación; los ejes de Android son +1 arriba / +1 derecha. */
    private fun sendWheel(overX: Float, overY: Float) {
        val p = _position.value ?: return
        dispatchMouse(MotionEvent.ACTION_SCROLL, p) { coords ->
            if (overY != 0f) coords.setAxisValue(MotionEvent.AXIS_VSCROLL, if (overY > 0) -1f else 1f)
            if (overX != 0f) coords.setAxisValue(MotionEvent.AXIS_HSCROLL, if (overX > 0) 1f else -1f)
        }
    }

    private inline fun dispatchMouse(action: Int, p: CursorPosition, axes: (MotionEvent.PointerCoords) -> Unit) {
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            x = p.x
            y = p.y
            axes(this)
        }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now, now, action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        webView.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    private companion object {
        const val BASE_STEP_DP = 10f
        const val ACCEL_DP = 3f
        const val MAX_STEP_DP = 48f
        const val TAP_MS = 60L
    }
}
