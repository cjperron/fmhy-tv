package com.fmhytv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FmhyParserTest {

    private val sample = """
        ***
        **[◄◄ Back to Wiki Index](https://www.reddit.com/r/FREEMEDIAHECKYEAH/wiki/index)**
        ***

        # ► Streaming Sites

        ## ▷ Stream Aggregators

        * **Note** - Sites that check and play streams. See the [grading page](https://github.com/fmhy/FMHY/wiki/Stream-Site-Grading).

        ***

        * 🌟 **[ArrowTV](https://arrowtv.net/)**, [2](https://arrowtv.st/) or [Cinezo](https://www.cinezo.st/), [2](https://www.flikhub.net/) - 4K / Dual Audio / External Subs / Ad-Toggle
        * ⭐ **[7Movies](https://7movies.ws/)**, [2](https://7movies.ac/) - 4K / Dual Audio / [Mirrors](https://7domains.fans/) / [Discord](https://discord.gg/x)
        * ⭐ **[P-Stream Forks](https://www.reddit.com/r/FREEMEDIAHECKYEAH/wiki/video#wiki_.25B7_p-stream_forks)** - 4K
        * [AZMovies](https://azmovies.to/) - 1080p / External Subs
        * ★ **[Legacy](https://legacy.example/)** - Old star marker

        ## ▷ Video Streaming

        * ⭐ **[VK](https://vkvideo.ru/)** / [Enhancement Extension](https://vknext.net/)

        # ► Specialty Streaming

        * ↪️ **[Documentary Sites](https://www.reddit.com/r/FREEMEDIAHECKYEAH/wiki/edu)**
        * ⭐ **[Ubu](https://ubu.com/film/)** - Short Films / Avant-Garde

        ## ▷ Anime Streaming

        * 🌐 **[⁠EverythingMoe](https://everythingmoe.com/)** - Anime Site Index
        * 🌟 **[animepahe](https://animepahe.pw/)** - Hard Sub / Dub

        # ► Live TV / Sports

        ## ▷ Live Sports

        * ⭐ **[TimStreams](https://tim-streams.com/)**, [2](https://timstreams.co.rw/) - Live Events / [Discord](https://discord.gg/x)

        ## ▷ IPTV Tools

        * [Some Tool](https://tool.example/) - Not a site

        # ► Download Sites

        * [Downloader](https://dl.example/) - Should be filtered out
    """.trimIndent()

    @Test
    fun parsesStreamingCategoriesOnly() {
        val categories = FmhyParser.parse(sample)
        val titles = categories.map { it.title }
        assertEquals(
            listOf("Stream Aggregators", "Video Streaming", "Specialty Streaming", "Anime Streaming", "Live Sports"),
            titles,
        )
        assertTrue(categories.none { c -> c.sites.any { it.name == "Downloader" || it.name == "Some Tool" } })
    }

    @Test
    fun parsesEntryWithMirrorsAndAlternatives() {
        val aggregators = FmhyParser.parse(sample).first { it.title == "Stream Aggregators" }
        val arrow = aggregators.sites.first { it.name == "ArrowTV" }
        assertEquals("https://arrowtv.net/", arrow.url)
        assertEquals("arrowtv.net", arrow.host)
        assertEquals(SiteTier.SUPERSTAR, arrow.tier)
        assertEquals("4K · Dual Audio · External Subs · Ad-Toggle", arrow.description)
        assertEquals(
            listOf("ArrowTV 2", "Cinezo", "Cinezo 2"),
            arrow.mirrors.map { it.label },
        )
    }

    @Test
    fun dropsLinkOnlyDescriptionSegmentsAndMetaLinks() {
        val aggregators = FmhyParser.parse(sample).first { it.title == "Stream Aggregators" }
        val sevenMovies = aggregators.sites.first { it.name == "7Movies" }
        assertEquals("4K · Dual Audio", sevenMovies.description)
        assertFalse(aggregators.sites.any { it.name == "P-Stream Forks" })
    }

    @Test
    fun recommendedSitesComeFirst() {
        val aggregators = FmhyParser.parse(sample).first { it.title == "Stream Aggregators" }
        assertEquals(listOf("ArrowTV", "7Movies", "Legacy", "AZMovies"), aggregators.sites.map { it.name })
        assertEquals(SiteTier.STAR, aggregators.sites.first { it.name == "Legacy" }.tier)
    }

    @Test
    fun indexSitesGoLastAndInvisibleCharsAreStripped() {
        val anime = FmhyParser.parse(sample).first { it.title == "Anime Streaming" }
        assertEquals(listOf("animepahe", "EverythingMoe"), anime.sites.map { it.name })
        assertEquals(SiteTier.INDEX, anime.sites.last().tier)
    }

    @Test
    fun sideLinksAfterSlashAreIgnored() {
        val video = FmhyParser.parse(sample).first { it.title == "Video Streaming" }
        val vk = video.sites.single()
        assertEquals("VK", vk.name)
        assertTrue(vk.mirrors.isEmpty())
        assertEquals("", vk.description)
    }

    @Test
    fun skipsNotesAndCrossReferences() {
        assertNull(FmhyParser.parseEntry("**Note** - Something [x](https://x.com)", "c"))
        assertNull(FmhyParser.parseEntry("↪️ **[Docs](https://www.reddit.com/r/FREEMEDIAHECKYEAH/wiki/edu)**", "c"))
    }

    @Test
    fun splitTopLevelIgnoresSeparatorsInsideLinks() {
        val (head, tail) = FmhyParser.splitTopLevel("[A - B](https://a.com/x-y) - desc", " - ")
        assertEquals("[A - B](https://a.com/x-y)", head)
        assertEquals("desc", tail)
    }

    @Test
    fun fallsBackToAllCategoriesWhenFilterMatchesNothing() {
        val md = """
            # ► Something Else
            * [Site](https://site.example/) - desc
        """.trimIndent()
        assertEquals(1, FmhyParser.parse(md).size)
    }
}
