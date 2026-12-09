package com.fmhytv.data

/** Marcadores de FMHY: 🌟 súper-recomendado, ⭐/★ recomendado, 🌐 índice de sitios. */
enum class SiteTier(val order: Int) {
    SUPERSTAR(0),
    STAR(1),
    NORMAL(2),
    INDEX(3),
}

data class SiteLink(val label: String, val url: String)

data class Site(
    val name: String,
    val url: String,
    val host: String,
    val description: String,
    val tier: SiteTier,
    /** Dominios espejo ("[2](...)") y alternativas ("or [Otro](...)") de la misma entrada. */
    val mirrors: List<SiteLink>,
    val category: String,
) {
    val isRecommended: Boolean get() = tier == SiteTier.SUPERSTAR || tier == SiteTier.STAR
    val key: String get() = "$category|$url"
}

data class Category(
    val title: String,
    /** Encabezado de nivel 1 (`# ► ...`) al que pertenece. */
    val section: String,
    val sites: List<Site>,
) {
    val key: String get() = "$section/$title"
}

enum class DataOrigin { NETWORK, CACHE, STALE_CACHE }

data class DirectoryData(
    val categories: List<Category>,
    val origin: DataOrigin,
    val fetchedAt: Long,
    val sourceUrl: String?,
) {
    val siteCount: Int get() = categories.sumOf { it.sites.size }
}
