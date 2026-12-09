package com.fmhytv.adblock

import android.content.Context
import android.util.Log

/**
 * Motor MVP: `HashSet<String>` de hosts cargado desde `assets/hosts_blocklist.txt`.
 *
 * Formatos aceptados por línea (comentarios con `#` o `!`):
 * - `ejemplo.com`
 * - `0.0.0.0 ejemplo.com` / `127.0.0.1 ejemplo.com` (formato hosts)
 * - `||ejemplo.com^` (filtro de red simple de uBlock/AdGuard)
 *
 * Un host bloquea también todos sus subdominios.
 */
class HostSetAdBlockEngine(
    context: Context,
    private val assetName: String = "hosts_blocklist.txt",
) : AdBlockEngine {

    private val appContext = context.applicationContext

    private val hosts: Set<String> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { load() }

    override val name: String = "HostSet"
    override val ruleCount: Int get() = hosts.size

    override fun preload() {
        hosts.size
    }

    override fun isBlockedHost(host: String): Boolean {
        var candidate = host.lowercase().trimEnd('.')
        val set = hosts
        while (true) {
            if (candidate in set) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
            if (candidate.indexOf('.') < 0) return false // no comparar contra el TLD pelado
        }
    }

    private fun load(): Set<String> {
        val result = HashSet<String>(4096)
        runCatching {
            appContext.assets.open(assetName).bufferedReader().useLines { lines ->
                lines.forEach { raw -> parseLine(raw)?.let(result::add) }
            }
        }.onFailure { Log.w(TAG, "No se pudo leer $assetName", it) }
        Log.i(TAG, "Blocklist cargada: ${result.size} hosts")
        return result
    }

    private fun parseLine(raw: String): String? {
        var line = raw.substringBefore('#').trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) return null
        if (line.startsWith("||")) line = line.removePrefix("||").substringBefore('^').substringBefore('/')
        val parts = line.split(Regex("\\s+"))
        val host = when {
            parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::") -> parts[1]
            else -> parts[0]
        }.lowercase().trimEnd('.')
        if (host.isEmpty() || host == "localhost" || !host.contains('.') || host.contains('*')) return null
        return host
    }

    private companion object {
        const val TAG = "AdBlock"
    }
}
