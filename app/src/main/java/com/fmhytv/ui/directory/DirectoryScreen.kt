package com.fmhytv.ui.directory

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.fmhytv.appContainer
import com.fmhytv.data.Category
import com.fmhytv.data.DataOrigin
import com.fmhytv.data.Site
import com.fmhytv.data.SiteLink
import com.fmhytv.data.SiteTier
import com.fmhytv.ui.theme.FmhyColors

private val ScreenPadding = 48.dp
private val CardShape = RoundedCornerShape(14.dp)

@Composable
fun DirectoryScreen(onOpenSite: (title: String, url: String) -> Unit) {
    val container = LocalContext.current.appContainer
    val vm: DirectoryViewModel = viewModel { DirectoryViewModel(container.repository) }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var mirrorSite by remember { mutableStateOf<Site?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopBar(state = state, query = query, onQueryChange = vm::onQueryChange, onRefresh = vm::refresh)

        when (val s = state) {
            DirectoryUiState.Loading -> CenterMessage("Cargando directorio de FMHY…")
            is DirectoryUiState.Error -> ErrorContent(s.message, onRetry = vm::refresh)
            is DirectoryUiState.Ready -> {
                val categories = remember(s.data, query) { filterCategories(s.data.categories, query) }
                if (categories.isEmpty()) {
                    CenterMessage("Sin resultados para \"$query\"")
                } else {
                    CategoryList(
                        categories = categories,
                        restoreKey = vm.lastFocusedKey,
                        onFocused = { vm.lastFocusedKey = it.key },
                        onOpen = { site -> onOpenSite(site.name, site.url) },
                        onLongPress = { site -> if (site.mirrors.isNotEmpty()) mirrorSite = site },
                    )
                }
            }
        }
    }

    mirrorSite?.let { site ->
        MirrorDialog(
            site = site,
            onDismiss = { mirrorSite = null },
            onPick = { link ->
                mirrorSite = null
                onOpenSite(site.name, link.url)
            },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Barra superior
// ---------------------------------------------------------------------------------------------

@Composable
private fun TopBar(
    state: DirectoryUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val refreshing = (state as? DirectoryUiState.Ready)?.refreshing == true || state is DirectoryUiState.Loading
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenPadding, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column {
            Text(
                text = "FMHY·TV",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = statusText(state),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        SearchBox(query = query, onQueryChange = onQueryChange, modifier = Modifier.weight(1f))
        Button(onClick = onRefresh, enabled = !refreshing) {
            Text(if (refreshing) "Actualizando…" else "⟳  Refrescar lista")
        }
    }
}

private fun statusText(state: DirectoryUiState): String = when (state) {
    DirectoryUiState.Loading -> "Descargando listado…"
    is DirectoryUiState.Error -> "Sin datos"
    is DirectoryUiState.Ready -> {
        val data = state.data
        val whenText = DateUtils.getRelativeTimeSpanString(data.fetchedAt).toString()
        val origin = when (data.origin) {
            DataOrigin.NETWORK -> "actualizado"
            DataOrigin.CACHE -> "caché"
            DataOrigin.STALE_CACHE -> "sin conexión, caché"
        }
        val error = state.refreshError?.let { " · error: $it" }.orEmpty()
        "${data.siteCount} sitios · $origin $whenText$error"
    }
}

/**
 * Buscador apto para D-pad: en reposo es una superficie enfocable (no abre el teclado al pasar
 * por encima); OK la convierte en campo de texto con teclado. ABAJO o "Buscar" vuelven a la grilla.
 */
@Composable
private fun SearchBox(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var editing by remember { mutableStateOf(false) }
    var refocusSurface by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val surfaceFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pillShape = RoundedCornerShape(26.dp)

    fun stopEditing(moveDown: Boolean) {
        keyboard?.hide()
        if (moveDown) focusManager.moveFocus(FocusDirection.Down) else refocusSurface = true
        editing = false
    }

    BackHandler(enabled = editing) { stopEditing(moveDown = false) }

    if (editing) {
        Box(
            modifier = modifier
                .height(52.dp)
                .clip(pillShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(2.dp, MaterialTheme.colorScheme.primary, pillShape)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { stopEditing(moveDown = true) },
                    onDone = { stopEditing(moveDown = true) },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                            stopEditing(moveDown = true)
                            true
                        } else {
                            false
                        }
                    },
            )
        }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { fieldFocus.requestFocus() }
            keyboard?.show()
        }
    } else {
        Surface(
            onClick = { editing = true },
            onLongClick = { onQueryChange("") },
            modifier = modifier
                .height(52.dp)
                .focusRequester(surfaceFocus),
            shape = ClickableSurfaceDefaults.shape(pillShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surface,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                focusedContentColor = MaterialTheme.colorScheme.onSurface,
            ),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), shape = pillShape),
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("🔍", fontSize = 18.sp)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = query.ifBlank { "Buscar sitio (nombre, dominio, descripción)…" },
                    color = if (query.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (query.isNotBlank()) {
                    Text(
                        text = "mantener OK: limpiar",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        LaunchedEffect(refocusSurface) {
            if (refocusSurface) {
                withFrameNanos { }
                runCatching { surfaceFocus.requestFocus() }
                refocusSurface = false
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Grilla de categorías
// ---------------------------------------------------------------------------------------------

@Composable
private fun CategoryList(
    categories: List<Category>,
    restoreKey: String?,
    onFocused: (Site) -> Unit,
    onOpen: (Site) -> Unit,
    onLongPress: (Site) -> Unit,
) {
    val listState = rememberLazyListState()
    // Se recrea al volver a esta pantalla: restaura el foco una sola vez por visita.
    var restorePending by remember { mutableStateOf(true) }
    val target = restoreKey?.takeIf { key -> categories.any { c -> c.sites.any { it.key == key } } }
        ?: categories.firstOrNull()?.sites?.firstOrNull()?.key

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        itemsIndexed(categories, key = { _, c -> c.key }) { _, category ->
            CategoryRow(
                category = category,
                restoreTarget = if (restorePending) target else null,
                onRestored = { restorePending = false },
                onFocused = onFocused,
                onOpen = onOpen,
                onLongPress = onLongPress,
            )
        }
    }
}

@Composable
private fun CategoryRow(
    category: Category,
    restoreTarget: String?,
    onRestored: () -> Unit,
    onFocused: (Site) -> Unit,
    onOpen: (Site) -> Unit,
    onLongPress: (Site) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.padding(start = ScreenPadding, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = category.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.width(12.dp))
            val sectionLabel = if (category.section != category.title && category.section.isNotBlank()) {
                "${category.section} · "
            } else {
                ""
            }
            Text(
                text = "$sectionLabel${category.sites.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(category.sites, key = { it.key }) { site ->
                SiteCard(
                    site = site,
                    requestInitialFocus = site.key == restoreTarget,
                    onRestored = onRestored,
                    onFocused = { onFocused(site) },
                    onClick = { onOpen(site) },
                    onLongClick = { onLongPress(site) },
                )
            }
        }
    }
}

@Composable
private fun SiteCard(
    site: Site,
    requestInitialFocus: Boolean,
    onRestored: () -> Unit,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    val restingBorder = if (site.isRecommended) {
        Border(BorderStroke(1.5.dp, FmhyColors.Gold.copy(alpha = 0.55f)), shape = CardShape)
    } else {
        Border.None
    }

    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier
            .size(width = 260.dp, height = 140.dp)
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) onFocused() },
        shape = CardDefaults.shape(CardShape),
        colors = CardDefaults.colors(
            containerColor = if (site.isRecommended) FmhyColors.SurfaceStarred else MaterialTheme.colorScheme.surface,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        scale = CardDefaults.scale(focusedScale = 1.06f),
        border = CardDefaults.border(
            border = restingBorder,
            focusedBorder = Border(BorderStroke(3.dp, FmhyColors.Cyan), shape = CardShape),
        ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TierBadge(site.tier)
                Text(
                    text = site.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = site.host,
                style = MaterialTheme.typography.labelSmall,
                color = FmhyColors.Cyan.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = site.description.ifBlank { "—" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            if (site.mirrors.isNotEmpty()) {
                Text(
                    text = "+${site.mirrors.size} espejos · mantener OK",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                )
            }
        }
    }

    if (requestInitialFocus) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { requester.requestFocus() }
            onRestored()
        }
    }
}

@Composable
private fun TierBadge(tier: SiteTier) {
    val (glyph, color) = when (tier) {
        SiteTier.SUPERSTAR -> "🌟" to FmhyColors.Gold
        SiteTier.STAR -> "★" to FmhyColors.Gold
        SiteTier.INDEX -> "🌐" to FmhyColors.OnSurfaceMuted
        SiteTier.NORMAL -> return
    }
    Text(text = glyph, color = color, fontSize = 15.sp, modifier = Modifier.padding(end = 6.dp))
}

// ---------------------------------------------------------------------------------------------
// Estados auxiliares y diálogo de espejos
// ---------------------------------------------------------------------------------------------

@Composable
private fun CenterMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ErrorContent(message: String, onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("No se pudo cargar el directorio", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onRetry, modifier = Modifier.focusRequester(focus)) { Text("Reintentar") }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
}

@Composable
private fun MirrorDialog(site: Site, onDismiss: () -> Unit, onPick: (SiteLink) -> Unit) {
    val firstFocus = remember { FocusRequester() }
    val options = remember(site) { listOf(SiteLink("${site.name} (principal)", site.url)) + site.mirrors }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                Modifier
                    .widthIn(min = 420.dp, max = 640.dp)
                    .padding(28.dp),
            ) {
                Text(site.name, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Elige un dominio o espejo",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(options, key = { _, link -> link.url }) { index, link ->
                        ListItem(
                            selected = false,
                            onClick = { onPick(link) },
                            headlineContent = { Text(link.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(link.url, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        )
                    }
                }
            }
        }
        // Dentro del Dialog: su ventana ya existe cuando se pide el foco.
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { firstFocus.requestFocus() }
        }
    }
}
