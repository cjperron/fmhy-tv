package com.fmhytv.data

import java.net.URI

/**
 * Parser del markdown de FMHY (`docs/video.md`). Puro Kotlin/JVM: testeable sin Android.
 *
 * Formato típico de una entrada:
 * ```
 * * 🌟 **[ArrowTV](https://arrowtv.net/)**, [2](https://arrowtv.st/) or [Cinezo](https://cinezo.st/) - 4K / Dual Audio / [Discord](...)
 * ```
 * - Antes del primer " - " (fuera de corchetes/paréntesis) están los enlaces del sitio; los
 *   enlaces numéricos son espejos del nombre anterior y los nombrados son alternativas.
 * - Lo que sigue a " / " en esa cabecera son enlaces secundarios (GitHub, Discord...) y se ignoran.
 * - Tras " - " viene la descripción; los segmentos que son solo un enlace se descartan.
 */
object FmhyParser {

    private val LINK = Regex("""\[([^\[\]]*)]\((\S+?)\)""")
    private val WHOLE_LINK = Regex("""^\[[^\[\]]*]\(\S+?\)$""")
    private val INVISIBLE = Regex("[\\u200B-\\u200D\\u2060\\uFEFF]")
    private val NUMERIC = Regex("""^\d+$""")

    private val SUPERSTAR_MARKERS = listOf("🌟")
    private val STAR_MARKERS = listOf("⭐", "★")
    private val INDEX_MARKERS = listOf("🌐")
    private val SKIP_MARKERS = listOf("↪")

    /** Enlaces internos de FMHY (wiki, reddit) que no son sitios de streaming. */
    private val META_URL_PARTS = listOf(
        "reddit.com/r/freemediaheckyeah",
        "fmhy.net",
        "fmhy.pages.dev",
        "github.com/fmhy",
    )

    /**
     * @param streamingOnly si es true conserva solo secciones de streaming / anime / TV en vivo.
     * Si el filtro no encuentra nada (FMHY cambió sus títulos) devuelve todas las categorías.
     */
    fun parse(markdown: String, streamingOnly: Boolean = true): List<Category> {
        val all = parseAll(markdown)
        if (!streamingOnly) return all
        return all.filter { isStreamingSection(it.section, it.title) }.ifEmpty { all }
    }

    internal fun isStreamingSection(section: String, title: String): Boolean {
        val top = section.lowercase()
        val sub = if (title == section) "" else title.lowercase()
        val topOk = (top.contains("stream") || top.contains("live tv") || top.contains("sports")) &&
            listOf("app", "download", "torrent", "tool").none { top.contains(it) }
        val subBad = listOf("iptv", "app", "download", "torrent", "tool", "telegram").any { sub.contains(it) }
        return topOk && !subBad
    }

    private fun parseAll(markdown: String): List<Category> {
        val result = mutableListOf<Category>()
        var h1 = ""
        var h2: String? = null
        var sites = mutableListOf<Site>()
        var seen = HashSet<String>()

        fun flush() {
            if (sites.isNotEmpty()) {
                result += Category(
                    title = h2 ?: h1,
                    section = h1,
                    sites = sites.sortedBy { it.tier.order }, // sortedBy es estable: respeta el orden de FMHY
                )
            }
            sites = mutableListOf()
            seen = HashSet()
        }

        markdown.lineSequence().forEach { raw ->
            val line = raw.replace(INVISIBLE, "").trimEnd()
            when {
                line.startsWith("# ") -> {
                    flush(); h1 = cleanHeading(line.substring(2)); h2 = null
                }
                line.startsWith("## ") -> {
                    flush(); h2 = cleanHeading(line.substring(3))
                }
                line.startsWith("* ") || line.startsWith("- ") -> {
                    parseEntry(line.substring(2), h2 ?: h1)?.let { if (seen.add(it.url)) sites += it }
                }
            }
        }
        flush()
        return result
    }

    internal fun cleanHeading(text: String): String =
        text.replace(LINK) { it.groupValues[1] }
            .replace("►", "")
            .replace("▷", "")
            .replace("*", "")
            .trim()

    internal fun parseEntry(text: String, category: String): Site? {
        var body = text.replace(INVISIBLE, "").trim()
        if (body.startsWith("**Note**", ignoreCase = true)) return null
        if (SKIP_MARKERS.any { body.startsWith(it) }) return null

        val tier = when {
            SUPERSTAR_MARKERS.any { body.startsWith(it) } -> SiteTier.SUPERSTAR
            STAR_MARKERS.any { body.startsWith(it) } -> SiteTier.STAR
            INDEX_MARKERS.any { body.startsWith(it) } -> SiteTier.INDEX
            else -> SiteTier.NORMAL
        }

        val start = body.indexOfFirst { it == '[' || it == '*' }
        if (start < 0) return null
        body = body.substring(start).replace("**", "")

        val (head, desc) = splitTopLevel(body, " - ")
        val group = splitTopLevel(head, " / ").first
        val links = LINK.findAll(group)
            .map { SiteLink(cleanLabel(it.groupValues[1]), it.groupValues[2].trim()) }
            .filter { isWebUrl(it.url) }
            .toList()

        val main = links.firstOrNull() ?: return null
        if (main.label.isBlank() || NUMERIC.matches(main.label) || isMetaUrl(main.url)) return null

        val mirrors = buildList {
            var lastNamed = main.label
            for (link in links.drop(1)) {
                if (isMetaUrl(link.url)) continue
                if (NUMERIC.matches(link.label)) {
                    add(SiteLink("$lastNamed ${link.label}", link.url))
                } else {
                    lastNamed = link.label
                    add(link)
                }
            }
        }.filter { it.url != main.url }.distinctBy { it.url }

        return Site(
            name = main.label,
            url = main.url,
            host = hostOf(main.url),
            description = cleanDescription(desc.orEmpty()),
            tier = tier,
            mirrors = mirrors,
            category = category,
        )
    }

    /** Divide en la primera aparición de [sep] que esté fuera de `[...]` y `(...)`. */
    internal fun splitTopLevel(s: String, sep: String): Pair<String, String?> {
        var square = 0
        var paren = 0
        var i = 0
        while (i < s.length) {
            when (s[i]) {
                '[' -> square++
                ']' -> if (square > 0) square--
                '(' -> paren++
                ')' -> if (paren > 0) paren--
            }
            if (square == 0 && paren == 0 && s.startsWith(sep, i)) {
                return s.substring(0, i).trim() to s.substring(i + sep.length).trim()
            }
            i++
        }
        return s.trim() to null
    }

    private fun splitAllTopLevel(s: String, sep: String): List<String> {
        val parts = mutableListOf<String>()
        var rest: String? = s
        while (rest != null) {
            val (head, tail) = splitTopLevel(rest, sep)
            parts += head
            rest = tail
        }
        return parts
    }

    internal fun cleanDescription(desc: String): String {
        if (desc.isBlank()) return ""
        return splitAllTopLevel(desc, " / ")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !WHOLE_LINK.matches(it) }
            .joinToString(" · ") { segment ->
                segment.replace(LINK) { it.groupValues[1] }
                    .replace("`", "")
                    .replace("**", "")
                    .trim()
            }
    }

    private fun cleanLabel(label: String) = label.replace("`", "").replace(INVISIBLE, "").trim()

    private fun isWebUrl(url: String) = url.startsWith("https://") || url.startsWith("http://")

    private fun isMetaUrl(url: String): Boolean {
        val lower = url.lowercase()
        return META_URL_PARTS.any { lower.contains(it) }
    }

    internal fun hostOf(url: String): String =
        runCatching { URI(url).host }.getOrNull()?.removePrefix("www.") ?: url
}
