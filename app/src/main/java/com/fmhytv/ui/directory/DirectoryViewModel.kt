package com.fmhytv.ui.directory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fmhytv.data.Category
import com.fmhytv.data.DirectoryData
import com.fmhytv.data.FmhyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface DirectoryUiState {
    data object Loading : DirectoryUiState
    data class Error(val message: String) : DirectoryUiState
    data class Ready(
        val data: DirectoryData,
        val refreshing: Boolean = false,
        val refreshError: String? = null,
    ) : DirectoryUiState
}

class DirectoryViewModel(private val repository: FmhyRepository) : ViewModel() {

    private val _uiState = MutableStateFlow<DirectoryUiState>(DirectoryUiState.Loading)
    val uiState: StateFlow<DirectoryUiState> = _uiState.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** Última tarjeta enfocada: se restaura el foco al volver del navegador. */
    var lastFocusedKey: String? = null

    private var loadJob: Job? = null

    init {
        load(force = false)
    }

    fun onQueryChange(value: String) {
        _query.value = value
    }

    fun refresh() = load(force = true)

    private fun load(force: Boolean) {
        if (loadJob?.isActive == true) return
        val previous = _uiState.value as? DirectoryUiState.Ready
        _uiState.value = previous?.copy(refreshing = true, refreshError = null) ?: DirectoryUiState.Loading

        loadJob = viewModelScope.launch {
            _uiState.value = try {
                DirectoryUiState.Ready(repository.load(forceRefresh = force))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: e.javaClass.simpleName
                previous?.copy(refreshing = false, refreshError = message) ?: DirectoryUiState.Error(message)
            }
        }
    }
}

/** Filtro de búsqueda rápida: nombre, dominio o descripción. */
fun filterCategories(categories: List<Category>, query: String): List<Category> {
    val q = query.trim()
    if (q.isEmpty()) return categories
    return categories.mapNotNull { category ->
        val matches = category.sites.filter {
            it.name.contains(q, ignoreCase = true) ||
                it.host.contains(q, ignoreCase = true) ||
                it.description.contains(q, ignoreCase = true)
        }
        if (matches.isEmpty()) null else category.copy(sites = matches)
    }
}
