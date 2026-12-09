package com.fmhytv.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.webkit.WebView

/**
 * WebView que entrega las teclas a [keyInterceptor] ANTES que a Chromium.
 *
 * `WebView.dispatchKeyEvent` delega directamente en el proveedor de Chromium, así que un
 * `setOnKeyListener` no llega a ver las flechas: Chromium las usa para su scroll nativo (40 px por
 * pulsación) y la navegación espacial nunca se dispara. Interceptar aquí es la única vía fiable.
 */
@SuppressLint("ViewConstructor")
class TvWebView(context: Context) : WebView(context) {

    /** Devuelve true si consumió el evento. */
    var keyInterceptor: ((KeyEvent) -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyInterceptor?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }
}
