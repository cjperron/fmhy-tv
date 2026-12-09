package com.fmhytv.ui.browser

import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fmhytv.appContainer
import com.fmhytv.ui.theme.FmhyColors
import kotlinx.coroutines.delay

private const val STALE_STREAM_EVENT_MS = 3_000L

/**
 * Pantalla del navegador blindado. Todo el control con D-pad lo resuelve [TvBrowser] (teclas ->
 * `window.__tvNav`); aquí solo se orquesta el ciclo de vida, ATRÁS y los overlays.
 */
@Composable
fun WebViewScreen(
    url: String,
    onExit: () -> Unit,
    onStreamCaptured: (CapturedStream) -> Unit,
    playInWebRequest: String? = null,
    onPlayInWebHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val container = context.appContainer
    val vm: BrowserViewModel = viewModel {
        BrowserViewModel(url, container.adBlocker, container.imageClient, container.browserPrefs)
    }

    val generation by vm.generation.collectAsStateWithLifecycle()
    val browser = remember(generation) { vm.obtainBrowser(context) }
    val progress by vm.progress.collectAsStateWithLifecycle()
    val customView by vm.customView.collectAsStateWithLifecycle()
    val blocked by vm.blocked.collectAsStateWithLifecycle()

    val currentOnExit by rememberUpdatedState(onExit)
    val currentOnStream by rememberUpdatedState(onStreamCaptured)

    var railOpen by remember { mutableStateOf(false) }
    var liteMode by remember { mutableStateOf(container.browserPrefs.liteMode) }
    var message by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val cursorPosition by browser.cursor.position.collectAsStateWithLifecycle()

    fun closeRail() {
        railOpen = false
        browser.webView.requestFocus()
    }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is BrowserViewModel.Event.Stream -> {
                    val age = SystemClock.elapsedRealtime() - event.stream.capturedAt
                    if (age > STALE_STREAM_EVENT_MS) vm.resumeSniffing() else currentOnStream(event.stream)
                }
                BrowserViewModel.Event.Exit -> currentOnExit()
                BrowserViewModel.Event.OpenRail -> if (customView == null) railOpen = true
                is BrowserViewModel.Event.Message -> message = event.text to SystemClock.elapsedRealtime()
            }
        }
    }

    // Pausa/reanuda el WebView al abrir el reproductor, al salir de la app o al volver.
    LifecycleResumeEffect(browser) {
        browser.resume()
        onPauseOrDispose { browser.pause() }
    }

    // Volvimos del reproductor nativo porque falló: que reproduzca el sitio.
    LaunchedEffect(playInWebRequest, browser) {
        if (playInWebRequest != null) {
            browser.playInWeb(playInWebRequest)
            onPlayInWebHandled()
        }
    }

    BackHandler { browser.handleBack() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        key(generation) {
            AndroidView(
                factory = {
                    browser.webView.apply {
                        (parent as? ViewGroup)?.removeView(this)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        post { requestFocus() }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        CursorLayer(browser.cursor.position)

        if (cursorPosition == null && customView == null) {
            SideRail(
                open = railOpen,
                liteMode = liteMode,
                onSearch = {
                    closeRail()
                    browser.openSearch()
                },
                onCursor = {
                    railOpen = false
                    browser.startCursor()
                },
                onToggleLite = {
                    liteMode = !liteMode
                    vm.setLiteMode(liteMode)
                    closeRail()
                },
                onClose = ::closeRail,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
        BackHandler(enabled = railOpen) { closeRail() }

        MessageToast(message, Modifier.align(Alignment.BottomCenter))

        if (progress in 1..99) LoadingBar(progress)

        BlockedToast(blocked, Modifier.align(Alignment.BottomCenter))

        HintChip(
            show = !vm.hintShown,
            onShown = { vm.hintShown = true },
            modifier = Modifier.align(Alignment.BottomEnd),
        )

        customView?.let { view ->
            // Fullscreen HTML5 (<video> en pantalla completa dentro de la web)
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        (view.parent as? ViewGroup)?.removeView(view)
                        addView(
                            view,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            ),
                        )
                    }
                },
                onRelease = { it.removeAllViews() },
                modifier = Modifier.fillMaxSize(),
            )
            BackHandler { browser.exitFullscreen() }
        }
    }
}

@Composable
private fun LoadingBar(progress: Int) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(FmhyColors.Cyan.copy(alpha = 0.15f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress / 100f)
                .fillMaxHeight()
                .background(FmhyColors.Cyan),
        )
    }
}

@Composable
private fun BlockedToast(notice: BrowserViewModel.BlockedNotice?, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(notice) {
        if (notice != null) {
            visible = true
            delay(2_500)
            visible = false
        }
    }
    AnimatedVisibility(visible = visible && notice != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            text = "🛡  Bloqueado: ${notice?.host.orEmpty()}",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            modifier = Modifier
                .padding(bottom = 32.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xE0101820))
                .padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun MessageToast(message: Pair<String, Long>?, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(message) {
        if (message != null) {
            visible = true
            delay(3_500)
            visible = false
        }
    }
    AnimatedVisibility(visible = visible && message != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            text = message?.first.orEmpty(),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            modifier = Modifier
                .padding(bottom = 80.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xE0101820))
                .padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun HintChip(show: Boolean, onShown: () -> Unit, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(show) }
    LaunchedEffect(Unit) {
        if (show) {
            onShown()
            delay(6_000)
            visible = false
        }
    }
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            text = "◀ ▲ ▼ ▶ mover · OK clic · ▶ al final: buscar y cursor · ATRÁS volver",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier
                .padding(24.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xD0101820))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
