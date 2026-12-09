package com.fmhytv.ui.browser

import android.content.Context
import android.os.SystemClock
import android.view.View
import androidx.lifecycle.ViewModel
import com.fmhytv.BrowserPrefs
import com.fmhytv.adblock.AdBlockEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.OkHttpClient

/**
 * Mantiene vivo el [TvBrowser] mientras el destino del navegador esté en el back stack, de modo
 * que al volver del reproductor la página sigue exactamente donde estaba.
 */
class BrowserViewModel(
    private val startUrl: String,
    private val adBlocker: AdBlockEngine,
    private val imageClient: OkHttpClient,
    private val prefs: BrowserPrefs,
) : ViewModel(), TvBrowser.Callbacks {

    sealed interface Event {
        data class Stream(val stream: CapturedStream) : Event
        data object Exit : Event

        /** Flecha derecha sin nada más a la derecha: se abre el panel lateral. */
        data object OpenRail : Event
        data class Message(val text: String) : Event
    }

    data class BlockedNotice(val host: String, val reason: String, val id: Long = SystemClock.elapsedRealtime())

    private val _events = Channel<Event>(Channel.BUFFERED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private val _progress = MutableStateFlow(0)
    val progress: StateFlow<Int> = _progress.asStateFlow()

    private val _blocked = MutableStateFlow<BlockedNotice?>(null)
    val blocked: StateFlow<BlockedNotice?> = _blocked.asStateFlow()

    private val _customView = MutableStateFlow<View?>(null)
    val customView: StateFlow<View?> = _customView.asStateFlow()

    /** Se incrementa si el renderer muere: la UI recrea el WebView en la última URL. */
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()

    var hintShown = false

    private var browser: TvBrowser? = null
    private var resumeUrl: String = startUrl

    fun obtainBrowser(activityContext: Context): TvBrowser =
        browser?.also { it.attachTo(activityContext) }
            ?: TvBrowser(activityContext, resumeUrl, adBlocker, imageClient, prefs.liteMode, this).also { browser = it }

    fun setLiteMode(on: Boolean) {
        prefs.liteMode = on
        browser?.setLiteMode(on)
        _events.trySend(
            Event.Message(if (on) "Modo liviano: sin animaciones ni efectos pesados" else "Efectos completos: el sitio tal cual"),
        )
    }

    override fun onEdgeReached(direction: String) {
        if (direction == "right") _events.trySend(Event.OpenRail)
    }

    override fun onSearchUnavailable() {
        _events.trySend(Event.Message("No encontré un buscador en esta página: probá con el cursor"))
    }

    fun resumeSniffing() {
        browser?.resumeSniffing()
    }

    override fun onStreamDetected(stream: CapturedStream) {
        browser?.suspendForPlayback()
        _events.trySend(Event.Stream(stream))
    }

    override fun onNavigationBlocked(host: String, reason: String) {
        _blocked.value = BlockedNotice(host, reason)
    }

    override fun onExitRequested() {
        _events.trySend(Event.Exit)
    }

    override fun onProgress(progress: Int) {
        _progress.value = progress
    }

    override fun onCustomView(view: View?) {
        _customView.value = view
    }

    override fun onRendererGone(lastUrl: String) {
        resumeUrl = lastUrl
        _customView.value = null
        browser?.destroy()
        browser = null
        _generation.value += 1
    }

    override fun onCleared() {
        browser?.destroy()
        browser = null
    }
}
