package com.fmhytv.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Descarga y cachea el listado de video de FMHY.
 *
 * Estrategia:
 * 1. Caché en memoria (vida del proceso).
 * 2. Caché en disco con TTL ([CACHE_TTL_MS]); al expirar se revalida con `If-None-Match` (ETag),
 *    así un 304 cuesta unos pocos bytes.
 * 3. Si la red falla se sirve la copia en disco aunque esté vencida ([DataOrigin.STALE_CACHE]).
 */
class FmhyRepository(
    context: Context,
    private val client: OkHttpClient,
) {
    companion object {
        /**
         * Fuentes en orden de preferencia. La ruta original `fmhy/FMHY/main/docs/video.md`
         * devuelve 404 desde que FMHY reorganizó sus repos: hoy el markdown vive en `fmhy/edit`
         * y se espeja en la wiki de GitHub. Se conserva al final por si vuelve.
         */
        val SOURCE_URLS = listOf(
            "https://raw.githubusercontent.com/fmhy/edit/main/docs/video.md",
            "https://raw.githubusercontent.com/wiki/fmhy/FMHY/Streaming.md",
            "https://raw.githubusercontent.com/fmhy/FMHY/main/docs/video.md",
        )
        const val CACHE_TTL_MS = 6L * 60 * 60 * 1000
    }

    private val dir = File(context.filesDir, "fmhy").apply { mkdirs() }
    private val markdownFile = File(dir, "video.md")
    private val metaFile = File(dir, "video.meta") // línea 1: url de origen, línea 2: ETag

    private val mutex = Mutex()

    @Volatile
    private var memory: DirectoryData? = null

    suspend fun load(forceRefresh: Boolean = false): DirectoryData = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!forceRefresh) memory?.let { return@withLock it }

            val cached = readCache()
            if (!forceRefresh && cached != null && System.currentTimeMillis() - cached.savedAt < CACHE_TTL_MS) {
                return@withLock cached.toData(DataOrigin.CACHE).also { memory = it }
            }

            try {
                fetchFromNetwork(cached).also { memory = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                cached?.toData(DataOrigin.STALE_CACHE)?.also { memory = it }
                    ?: throw IOException("No se pudo descargar el listado de FMHY: ${e.message}", e)
            }
        }
    }

    private fun fetchFromNetwork(cached: CachedMarkdown?): DirectoryData {
        var lastError: Exception? = null
        for (url in SOURCE_URLS) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "text/plain, text/markdown, */*")
                    .apply {
                        if (cached?.etag != null && cached.sourceUrl == url) header("If-None-Match", cached.etag)
                    }
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.code == 304 && cached != null) {
                        markdownFile.setLastModified(System.currentTimeMillis())
                        return cached.copy(savedAt = System.currentTimeMillis()).toData(DataOrigin.NETWORK)
                    }
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code} en $url")

                    val body = response.body?.string().orEmpty()
                    val categories = FmhyParser.parse(body)
                    if (categories.isEmpty()) throw IOException("Formato inesperado en $url")

                    writeCache(body, url, response.header("ETag"))
                    return DirectoryData(categories, DataOrigin.NETWORK, System.currentTimeMillis(), url)
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Sin fuentes disponibles")
    }

    private data class CachedMarkdown(
        val markdown: String,
        val savedAt: Long,
        val sourceUrl: String?,
        val etag: String?,
    ) {
        fun toData(origin: DataOrigin) =
            DirectoryData(FmhyParser.parse(markdown), origin, savedAt, sourceUrl)
    }

    private fun readCache(): CachedMarkdown? {
        if (!markdownFile.exists()) return null
        return runCatching {
            val meta = if (metaFile.exists()) metaFile.readLines() else emptyList()
            CachedMarkdown(
                markdown = markdownFile.readText(),
                savedAt = markdownFile.lastModified(),
                sourceUrl = meta.getOrNull(0)?.takeIf { it.isNotBlank() },
                etag = meta.getOrNull(1)?.takeIf { it.isNotBlank() },
            )
        }.getOrNull()
    }

    private fun writeCache(markdown: String, sourceUrl: String, etag: String?) {
        runCatching {
            val tmp = File(dir, "video.md.tmp")
            tmp.writeText(markdown)
            if (!tmp.renameTo(markdownFile)) {
                markdownFile.writeText(markdown)
                tmp.delete()
            }
            metaFile.writeText("$sourceUrl\n${etag.orEmpty()}\n")
        }
    }
}
