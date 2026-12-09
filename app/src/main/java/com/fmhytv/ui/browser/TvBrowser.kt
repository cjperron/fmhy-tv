package com.fmhytv.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ScriptHandler
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.fmhytv.BuildConfig
import com.fmhytv.adblock.AdBlockEngine
import com.fmhytv.adblock.RequestType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Dueño del [WebView] "blindado": hardening, adblock, política anti-redirect, sniffing de streams,
 * puente de teclado D-pad -> `window.__tvNav` y toques nativos para iframes cross-origin.
 *
 * Vive en el ViewModel del destino de navegación para que la página siga intacta mientras el
 * reproductor nativo está abierto. Usa un [MutableContextWrapper] para poder reasignar la Activity.
 */
@SuppressLint("SetJavaScriptEnabled")
class TvBrowser(
    activityContext: Context,
    startUrl: String,
    private val adBlocker: AdBlockEngine,
    private val imageClient: OkHttpClient,
    liteMode: Boolean,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onStreamDetected(stream: CapturedStream)
        fun onNavigationBlocked(host: String, reason: String)
        fun onExitRequested()
        fun onProgress(progress: Int)
        fun onCustomView(view: View?)
        fun onRendererGone(lastUrl: String)

        /** La navegación espacial no tiene nada más en esa dirección (a la derecha: panel lateral). */
        fun onEdgeReached(direction: String)

        /** El atajo "Buscar" no encontró buscador en la página. */
        fun onSearchUnavailable()
    }

    private val appContext = activityContext.applicationContext
    private val contextWrapper = MutableContextWrapper(activityContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val policy = NavigationPolicy(adBlocker)
    private val sniffer = StreamSniffer()

    private val navScript: String by lazy { readAsset("spatial_nav.js") }
    private val guardScript: String by lazy { readAsset("popup_guard.js") }
    private val liteScript: String by lazy { readAsset("lite_mode.js") }

    /** Modo liviano: sin animaciones/sombras/blur y con imágenes TMDB más chicas. */
    @Volatile
    var liteMode: Boolean = liteMode
        private set
    private var startScriptHandler: ScriptHandler? = null

    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var centerLongPressFired = false
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(MIN_LONG_PRESS_MS)
    private var textFieldFocused = false
    private var destroyed = false
    private var resumed = false
    private var pendingWebPlay = false

    @Volatile
    private var currentUrl: String = startUrl

    /** UA de Chrome de escritorio con la misma versión mayor que el motor del WebView. */
    val userAgent: String = desktopUserAgent(appContext)

    val webView: TvWebView = TvWebView(contextWrapper)

    /** Cursor de emergencia (mantener OK o MENU). Se apaga solo al cambiar de página. */
    val cursor = TvCursor(webView)
    private var cursorPage: String? = null

    init {
        // Solo en debug: permite inspeccionar las páginas desde chrome://inspect o por CDP vía adb.
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        configureSettings()
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.setBackgroundColor(Color.BLACK)
        webView.webViewClient = Client()
        webView.webChromeClient = ChromeClient()
        webView.keyInterceptor = { event -> onKey(event.keyCode, event) }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        installBridge()
        installDocumentStartScripts()
        installServiceWorkerHook()
        active = this

        policy.trustUserNavigation(startUrl)
        webView.loadUrl(startUrl)
    }

    // -----------------------------------------------------------------------------------------
    // Configuración
    // -----------------------------------------------------------------------------------------

    private fun configureSettings() = with(webView.settings) {
        javaScriptEnabled = true
        domStorageEnabled = true
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
        mediaPlaybackRequiresUserGesture = false
        userAgentString = userAgent
        useWideViewPort = true
        loadWithOverviewMode = true
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = WebSettings.LOAD_DEFAULT
        applyDesktopIdentity(this)
    }

    /** Puente JS -> Kotlin: `window.TvBridge.postMessage(json)`. Solo se aceptan mensajes del frame principal. */
    private fun installBridge() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(webView, BRIDGE_NAME, setOf("*")) { _, message, _, isMainFrame, _ ->
                val data = message.data
                if (isMainFrame && data != null) handleBridgeMessage(data)
            }
        } else {
            webView.addJavascriptInterface(LegacyBridge(), BRIDGE_NAME)
        }
    }

    private inner class LegacyBridge {
        @JavascriptInterface
        fun postMessage(message: String) {
            mainHandler.post { handleBridgeMessage(message) }
        }
    }

    /** Inyecta los scripts antes que cualquier script de la página, en todos los frames. */
    private fun installDocumentStartScripts() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                startScriptHandler = WebViewCompat.addDocumentStartJavaScript(webView, startScript(), setOf("*"))
            }.onFailure { Log.w(TAG, "addDocumentStartJavaScript falló", it) }
        }
    }

    private fun startScript(): String = buildString {
        if (liteMode) append(liteScript).append('\n')
        append(guardScript).append('\n')
        append(navScript)
    }

    /** Cambia el modo liviano: el script de inicio es otro, así que se recarga la página. */
    fun setLiteMode(on: Boolean) {
        if (destroyed || on == liteMode) return
        liteMode = on
        startScriptHandler?.remove()
        startScriptHandler = null
        installDocumentStartScripts()
        webView.reload()
    }

    // -----------------------------------------------------------------------------------------
    // API pública (hilo principal)
    // -----------------------------------------------------------------------------------------

    fun attachTo(activityContext: Context) {
        contextWrapper.baseContext = activityContext
    }

    fun resume() {
        if (destroyed) return
        active = this
        webView.onResume()
        webView.resumeTimers()
        sniffer.resume()
        resumed = true
        if (pendingWebPlay) flushWebPlay()
    }

    fun pause() {
        resumed = false
        if (destroyed) return
        webView.evaluateJavascript("window.__tvNav&&window.__tvNav.pauseMedia()", null)
        webView.onPause()
        webView.pauseTimers()
    }

    /**
     * ExoPlayer no pudo leer el stream (p. ej. segmentos ofuscados que solo descifra el reproductor
     * JS del sitio): no se vuelve a capturar ese host y se reanuda el reproductor de la página.
     */
    fun playInWeb(streamUrl: String) {
        sniffer.preferWeb(streamUrl)
        pendingWebPlay = true
        if (resumed) flushWebPlay()
    }

    private fun flushWebPlay() {
        pendingWebPlay = false
        if (!destroyed) webView.evaluateJavascript("window.__tvNav&&window.__tvNav.playMedia()", null)
    }

    /** Reactiva el sniffer si una detección no terminó abriendo el reproductor. */
    fun resumeSniffing() {
        sniffer.resume()
    }

    /** Se llama al saltar al reproductor nativo: no más detecciones hasta volver. */
    fun suspendForPlayback() {
        sniffer.suspend()
        if (!destroyed) webView.evaluateJavascript("window.__tvNav&&window.__tvNav.pauseMedia()", null)
    }

    fun handleBack() {
        if (destroyed) return
        if (cursor.active) {
            exitCursorMode(focusUnderCursor = true)
            return
        }
        if (customViewCallback != null) {
            exitFullscreen()
            return
        }
        // El JS consume ATRÁS si hay que salir de un iframe "entrado" o de un fullscreen HTML.
        var handled = false
        val fallback = Runnable {
            if (!handled) {
                handled = true
                goBackOrExit()
            }
        }
        mainHandler.postDelayed(fallback, 500)
        webView.evaluateJavascript(
            "(function(){try{return !!(window.__tvNav&&window.__tvNav.back());}catch(e){return false;}})()",
        ) { result ->
            if (handled) return@evaluateJavascript
            handled = true
            mainHandler.removeCallbacks(fallback)
            if (result != "true") goBackOrExit()
        }
    }

    fun exitFullscreen() {
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        callbacks.onCustomView(null)
        webView.requestFocus()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        if (active === this) active = null
        mainHandler.removeCallbacksAndMessages(null)
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        cursor.hide()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.keyInterceptor = null
        webView.stopLoading()
        webView.loadUrl("about:blank")
        // pauseTimers/resumeTimers son globales del proceso: dejarlos activos para el próximo WebView.
        webView.resumeTimers()
        webView.removeAllViews()
        webView.destroy()
        contextWrapper.baseContext = appContext
    }

    // -----------------------------------------------------------------------------------------
    // Teclado: D-pad -> navegación espacial en JS
    // -----------------------------------------------------------------------------------------

    /** Panel lateral → "Cursor". */
    fun startCursor() {
        webView.requestFocus()
        enterCursorMode()
    }

    /** Panel lateral → "Buscar": enfoca el buscador del sitio (o lo abre) y deja el teclado listo. */
    fun openSearch() {
        if (destroyed) return
        webView.requestFocus()
        if (cursor.active) exitCursorMode(focusUnderCursor = false)
        webView.evaluateJavascript("(function(){var n=window.__tvNav;return n&&n.search?n.search():'missing';})()") { result ->
            if (destroyed) return@evaluateJavascript
            if (result == "\"none\"" || result == "\"missing\"" || result == "null") callbacks.onSearchUnavailable()
        }
    }

    /*
     * OK mantenido se decide por la duración real de la pulsación (marcas de tiempo del hardware),
     * no solo por la repetición de la tecla: en una TV lenta las repeticiones llegan tarde o no
     * llegan, y un OK mantenido terminaba siendo un clic.
     */
    private fun isLongPressUp(event: KeyEvent): Boolean = event.eventTime - event.downTime >= longPressMs

    private fun onKey(keyCode: Int, event: KeyEvent): Boolean {
        if (cursor.active) return onCursorKey(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) enterCursorMode()
            return true
        }
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            else -> null
        }
        if (direction != null) {
            if (event.action == KeyEvent.ACTION_DOWN) callNav("move('$direction')")
            return true // consumir también ACTION_UP para que el WebView no haga su propia navegación
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // Con un campo de texto enfocado, ENTER (teclado) va a la página para enviar el formulario.
                if (textFieldFocused && keyCode != KeyEvent.KEYCODE_DPAD_CENTER) return false
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            centerLongPressFired = false
                        } else if (!centerLongPressFired) {
                            // OK mantenido: modo cursor (para lo que las flechas no alcanzan).
                            centerLongPressFired = true
                            enterCursorMode()
                        }
                    }
                    KeyEvent.ACTION_UP -> {
                        if (!centerLongPressFired) {
                            if (isLongPressUp(event)) {
                                enterCursorMode()
                            } else {
                                sniffer.onUserAction()
                                callNav("click()")
                            }
                        }
                        centerLongPressFired = false
                    }
                }
                return true
            }
        }
        return false
    }

    /*
     * Modo cursor. Comparte con el modo seleccionar la detección de OK mantenido: el ACTION_UP que
     * sigue a un cambio de modo llega con centerLongPressFired = true y no hace clic.
     */
    private fun onCursorKey(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                if (event.action == KeyEvent.ACTION_DOWN) cursor.move(keyCode, event.repeatCount)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (textFieldFocused && keyCode != KeyEvent.KEYCODE_DPAD_CENTER) return false
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            centerLongPressFired = false
                        } else if (!centerLongPressFired) {
                            centerLongPressFired = true
                            exitCursorMode(focusUnderCursor = true)
                        }
                    }
                    KeyEvent.ACTION_UP -> {
                        if (!centerLongPressFired) {
                            if (isLongPressUp(event)) exitCursorMode(focusUnderCursor = true) else cursorClick()
                        }
                        centerLongPressFired = false
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_UP) exitCursorMode(focusUnderCursor = true)
                return true
            }
        }
        return false
    }

    private fun enterCursorMode() {
        if (destroyed || cursor.active || webView.width == 0) return
        cursorPage = pageKeyOf(currentUrl)
        cursor.show(webView.width / 2f, webView.height / 2f)
        // Arranca sobre el elemento enfocado, si hay uno visible.
        webView.evaluateJavascript(
            "(function(){var n=window.__tvNav;if(!n||!n.cursorMode)return null;n.cursorMode(true);return n.focusRect();})()",
        ) { result ->
            val json = runCatching { JSONObject(result) }.getOrNull() ?: return@evaluateJavascript
            val vw = json.optDouble("vw", 0.0)
            if (!cursor.active || vw <= 0) return@evaluateJavascript
            val scale = webView.width / vw
            cursor.show((json.optDouble("x") * scale).toFloat(), (json.optDouble("y") * scale).toFloat())
        }
    }

    /** Vuelve al modo seleccionar; con [focusUnderCursor] enfoca lo que quedó debajo del puntero. */
    private fun exitCursorMode(focusUnderCursor: Boolean) {
        val p = cursor.position.value ?: return
        cursor.hide()
        if (destroyed) return
        val w = webView.width
        val focus = if (focusUnderCursor && w > 0) "n.focusAt(${p.x}*innerWidth/$w,${p.y}*innerWidth/$w);" else ""
        webView.evaluateJavascript("(function(){var n=window.__tvNav;if(!n||!n.cursorMode)return;n.cursorMode(false);$focus})()", null)
    }

    /**
     * Clic del cursor. El link que hay debajo se registra como intención del usuario (igual que el
     * clic de la navegación espacial); si no, la política bloquearía la navegación a otro dominio.
     */
    private fun cursorClick() {
        val p = cursor.position.value ?: return
        val w = webView.width
        if (w == 0) return
        webView.evaluateJavascript(
            "(function(){var n=window.__tvNav;return n&&n.intentAt?n.intentAt(${p.x}*innerWidth/$w,${p.y}*innerWidth/$w):null;})()",
        ) { result ->
            if (destroyed || !cursor.active) return@evaluateJavascript
            // evaluateJavascript devuelve el valor como JSON: un string llega entre comillas.
            val href = result?.takeIf { it.length > 2 && it.startsWith("\"") }
                ?.let { runCatching { JSONArray("[$it]").getString(0) }.getOrNull() }
            if (!href.isNullOrEmpty()) policy.registerUserIntent(href)
            sniffer.onUserAction()
            cursor.tap()
        }
    }

    /** "Cambiar de página" para el modo cursor: otra URL sin contar el #fragmento. */
    private fun onUrlChanged(url: String) {
        if (cursor.active && pageKeyOf(url) != cursorPage) exitCursorMode(focusUnderCursor = false)
    }

    private fun pageKeyOf(url: String): String = url.substringBefore('#')

    private fun callNav(call: String) {
        if (destroyed) return
        webView.evaluateJavascript("(function(){if(!window.__tvNav)return 'missing';return window.__tvNav.$call;})()") { result ->
            if (result == "\"missing\"" && !destroyed) {
                injectScripts { webView.evaluateJavascript("window.__tvNav&&window.__tvNav.$call", null) }
            }
        }
    }

    private fun injectScripts(then: (() -> Unit)? = null) {
        if (liteMode) webView.evaluateJavascript(liteScript, null)
        webView.evaluateJavascript(guardScript, null)
        webView.evaluateJavascript(navScript) { then?.invoke() }
    }

    /** Respaldo para WebViews sin DOCUMENT_START_SCRIPT: compilar 1400 líneas en cada carga cuesta en una TV lenta. */
    private fun injectScriptsIfMissing() {
        webView.evaluateJavascript("typeof window.__tvNav") { type ->
            if (!destroyed && type != "\"object\"") injectScripts()
        }
    }

    private fun goBackOrExit() {
        if (destroyed) return
        if (webView.canGoBack()) webView.goBack() else callbacks.onExitRequested()
    }

    // -----------------------------------------------------------------------------------------
    // Puente JS
    // -----------------------------------------------------------------------------------------

    private fun handleBridgeMessage(raw: String) {
        if (destroyed) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("type")) {
            "intent" -> policy.registerUserIntent(json.optString("url"))
            "tap" -> dispatchTap(
                cssX = json.optDouble("x", -1.0),
                cssY = json.optDouble("y", -1.0),
                viewportWidth = json.optDouble("vw", 0.0),
            )
            "textfocus" -> textFieldFocused = json.optBoolean("on")
            "edge" -> if (!cursor.active) callbacks.onEdgeReached(json.optString("dir"))
            "showime" -> showKeyboard()
            "log" -> Log.d(TAG, "js: ${json.optString("msg")}")
        }
    }

    /** Teclado en pantalla para el campo enfocado (atajo "Buscar"). */
    private fun showKeyboard() {
        val imm = webView.context.getSystemService(InputMethodManager::class.java) ?: return
        webView.requestFocus()
        imm.restartInput(webView)
        imm.showSoftInput(webView, 0)
    }

    /** Simula un toque de pantalla (evento confiable) en coordenadas CSS del viewport visual. */
    private fun dispatchTap(cssX: Double, cssY: Double, viewportWidth: Double) {
        if (cssX < 0 || cssY < 0 || webView.width == 0) return
        val scale = if (viewportWidth > 0) webView.width / viewportWidth else webView.resources.displayMetrics.density.toDouble()
        val x = (cssX * scale).toFloat()
        val y = (cssY * scale).toFloat()
        val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, time: Long) {
            val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            webView.dispatchTouchEvent(event)
            event.recycle()
        }

        send(MotionEvent.ACTION_DOWN, downTime)
        mainHandler.postDelayed({
            if (!destroyed) {
                send(MotionEvent.ACTION_UP, SystemClock.uptimeMillis())
                webView.requestFocus()
            }
        }, 60)
    }

    // -----------------------------------------------------------------------------------------
    // Red: adblock + sniffing
    // -----------------------------------------------------------------------------------------

    internal fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (adBlocker.shouldBlock(url.toString(), url.host, currentUrl, RequestType.from(request))) {
            if (BuildConfig.DEBUG) Log.d(TAG, "Bloqueado: ${url.host}")
            return emptyResponse()
        }
        sniffer.observe(request, currentUrl, userAgent)
        sniffer.inspect(request, currentUrl, userAgent)?.let { stream ->
            mainHandler.post { if (!destroyed) callbacks.onStreamDetected(stream) }
        }
        if (liteMode) smallerImage(request)?.let { return it }
        return null
    }

    /**
     * Imágenes de TMDB en tamaño "original" (pósters y fondos de 2000-4000 px, 0,4-1,6 MB cada una):
     * se piden en w1280, que a 1080p se ve igual. En ArrowTV eran 3,6 de los 6,8 MB de la portada, y
     * decodificar un JPEG 4K ocupa ~33 MB de RAM en una TV con 2 GB.
     *
     * La respuesta vuelve al instante y la descarga ocurre recién cuando Chromium lee el contenido
     * ([LazyImageStream]): bloquear acá ocupaba hilos de red del WebView y frenaba toda la página
     * (la carga en frío de ArrowTV pasaba de 4 a 12 s). Si w1280 falla, se baja la original. OkHttp
     * cachea en disco porque lo que se entrega desde acá no entra en la caché HTTP del WebView.
     */
    private fun smallerImage(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (url.host != TMDB_IMAGE_HOST || !request.method.equals("GET", ignoreCase = true)) return null
        val path = url.path ?: return null
        if (!path.startsWith(TMDB_ORIGINAL)) return null
        val mime = IMAGE_MIME[path.substringAfterLast('.', "").lowercase()] ?: return null
        val smaller = url.buildUpon().path(TMDB_W1280 + path.removePrefix(TMDB_ORIGINAL)).build().toString()
        val accept = request.requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value ?: "image/*"
        return WebResourceResponse(
            mime, null, 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "max-age=604800"),
            LazyImageStream(smaller, url.toString(), accept),
        )
    }

    /** Descarga diferida hasta la primera lectura (que Chromium hace en sus propios hilos). */
    private inner class LazyImageStream(
        private val primary: String,
        private val fallback: String,
        private val accept: String,
    ) : InputStream() {
        private var delegate: InputStream? = null
        private var response: Response? = null

        private fun open(): InputStream =
            delegate ?: (fetch(primary) ?: fetch(fallback) ?: ByteArrayInputStream(ByteArray(0))).also { delegate = it }

        private fun fetch(url: String): InputStream? = runCatching {
            val r = imageClient.newCall(
                Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", accept).build(),
            ).execute()
            val body = r.body
            if (!r.isSuccessful || body == null) {
                r.close()
                null
            } else {
                response = r
                body.byteStream()
            }
        }.getOrNull()

        override fun read(): Int = open().read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = open().read(b, off, len)
        override fun close() {
            runCatching { delegate?.close() }
            runCatching { response?.close() }
        }
    }

    private inner class Client : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val decision = policy.evaluate(request)
            if (!decision.allowed) {
                Log.i(TAG, "Navegación bloqueada (${decision.reason}): ${request.url}")
                callbacks.onNavigationBlocked(decision.host, decision.reason)
                return true
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            intercept(request)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            currentUrl = url
            if (cursor.active) exitCursorMode(focusUnderCursor = false) // página nueva: modo seleccionar
        }

        override fun onPageFinished(view: WebView, url: String) {
            currentUrl = url
            // Respaldo para WebViews sin DOCUMENT_START_SCRIPT (los scripts son idempotentes).
            injectScriptsIfMissing()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            currentUrl = url // SPAs con history.pushState
            onUrlChanged(url)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "Renderer caído (crash=${detail.didCrash()})")
            val last = currentUrl
            mainHandler.post { callbacks.onRendererGone(last) }
            return true
        }
    }

    private inner class ChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            callbacks.onProgress(newProgress)
        }

        override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
            exitCursorMode(focusUnderCursor = false)
            customViewCallback?.onCustomViewHidden()
            customViewCallback = callback
            callbacks.onCustomView(view)
        }

        override fun onHideCustomView() {
            customViewCallback = null
            callbacks.onCustomView(null)
            webView.requestFocus()
        }

        // Diálogos JS: los anuncios los usan para atrapar al usuario. Se descartan en silencio.
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm(); return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel(); return true
        }

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
            result.cancel(); return true
        }

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm(); return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            request.deny()
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            callback.invoke(origin, false, false)
        }

        /** Evita el ícono gris de "play" que el WebView dibuja sobre los <video> sin poster. */
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    // -----------------------------------------------------------------------------------------

    private fun readAsset(name: String): String =
        appContext.assets.open(name).bufferedReader().use { it.readText() }

    companion object {
        private const val TAG = "TvBrowser"
        private const val BRIDGE_NAME = "TvBridge"
        private const val MIN_LONG_PRESS_MS = 450L
        private const val TMDB_IMAGE_HOST = "image.tmdb.org"
        private const val TMDB_ORIGINAL = "/t/p/original/"
        private const val TMDB_W1280 = "/t/p/w1280/"
        private val IMAGE_MIME = mapOf(
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "svg" to "image/svg+xml",
        )

        /** Navegador activo: destino de las peticiones de Service Workers (cliente global del proceso). */
        @Volatile
        private var active: TvBrowser? = null
        private var serviceWorkerHookInstalled = false

        private fun installServiceWorkerHook() {
            if (serviceWorkerHookInstalled) return
            serviceWorkerHookInstalled = true
            runCatching {
                ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                        active?.intercept(request)
                })
            }.onFailure { Log.w(TAG, "ServiceWorkerController no disponible", it) }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                runCatching {
                    ServiceWorkerControllerCompat.getInstance().serviceWorkerWebSettings
                        .setRequestedWithHeaderOriginAllowList(emptySet())
                }
            }
        }

        fun emptyResponse() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))

        private fun chromeMajor(context: Context): String = runCatching {
            Regex("""Chrome/(\d+)""").find(WebSettings.getDefaultUserAgent(context))?.groupValues?.get(1)
        }.getOrNull() ?: "131"

        private fun desktopUserAgent(context: Context): String =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${chromeMajor(context)}.0.0.0 Safari/537.36"

        /**
         * El WebView se delata en CADA petición: `X-Requested-With: com.fmhytv` y client hints
         * (`Sec-CH-UA: "Android WebView"`, `mobile ?1`, `platform "Android"`) que contradicen el UA de
         * escritorio. Hay hosts de embeds que con eso responden "Remove sandbox attributes on the
         * iframe tag" en lugar del reproductor. Aquí se quita el header y se alinean los client hints
         * con Chrome de escritorio en Linux. Ambas APIs dependen de la versión del WebView instalado.
         */
        private fun applyDesktopIdentity(settings: WebSettings) {
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "WebView features: XRW=${WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)} " +
                        "UA_METADATA=${WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)}",
                )
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet()) }
                    .onFailure { Log.w(TAG, "No se pudo quitar X-Requested-With", it) }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val major = Regex("""Chrome/(\d+)""").find(settings.userAgentString)?.groupValues?.get(1) ?: "131"
                val full = "$major.0.0.0"
                fun brand(name: String, version: String, fullVersion: String) = UserAgentMetadata.BrandVersion.Builder()
                    .setBrand(name).setMajorVersion(version).setFullVersion(fullVersion).build()
                runCatching {
                    WebSettingsCompat.setUserAgentMetadata(
                        settings,
                        UserAgentMetadata.Builder()
                            .setBrandVersionList(
                                listOf(brand("Google Chrome", major, full), brand("Chromium", major, full), brand("Not_A Brand", "24", "24.0.0.0")),
                            )
                            .setFullVersion(full)
                            .setPlatform("Linux")
                            .setPlatformVersion("6.8.0")
                            .setArchitecture("x86")
                            .setBitness(64)
                            .setModel("")
                            .setMobile(false)
                            .build(),
                    )
                }.onFailure { Log.w(TAG, "No se pudieron fijar los client hints", it) }
            }
        }
    }
}
