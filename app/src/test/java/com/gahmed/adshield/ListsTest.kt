package com.gahmed.adshield

import com.gahmed.adshield.core.Policy
import com.gahmed.adshield.core.RuleList
import com.gahmed.adshield.core.Verdict
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real lists that go into the APK (tools/fetch_lists.py fetches them before the build).
 * A bad list day fails the build instead of shipping.
 */
class ListsTest {
    private fun list(source: ListSource): RuleList {
        val file = File("src/main/assets/${source.asset}")
        assertTrue("run tools/fetch_lists.py first", file.exists())
        return GZIPInputStream(file.inputStream()).bufferedReader().useLines { RuleList.parse(it) }
    }

    private fun names(file: String): List<String> =
        File("src/test/resources/$file").readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun check(strength: Strength, adsWanted: Double, mayBreak: Set<String>) {
        // Without the never-block names, so this also proves the lists alone don't break them.
        val lists = strength.sources.map { list(it) }
        val broken = names("must-work.txt").filter { name -> lists.any { it.blocks(name) } } - mayBreak
        assertTrue("$strength breaks $broken", broken.isEmpty())

        val policy = Policy(lists, emptySet(), emptySet())
        val ads = names("ads.txt")
        val missed = ads.filter { policy.decide(it) != Verdict.BLOCK }
        println("$strength: blocked ${ads.size - missed.size}/${ads.size}, missed $missed")
        assertTrue("$strength misses $missed", ads.size - missed.size >= ads.size * adsWanted)
        for (source in strength.sources) assertTrue(list(source).size >= source.minimum)
    }

    @Test
    fun standard() = check(Strength.STANDARD, 0.92, emptySet())

    @Test
    fun strong() = check(Strength.STRONG, 0.94, setOf("www.googleadservices.com"))

    @Test
    fun extraLists() {
        val mustWork = names("must-work.txt")
        for (source in listOf(ListSource.XIAOMI, ListSource.THREAT)) {
            val loaded = list(source)
            assertTrue("${source.id} too small: ${loaded.size}", loaded.size >= source.minimum)
            val broken = mustWork.filter { loaded.blocks(it) }
            assertTrue("${source.id} breaks $broken", broken.isEmpty())
        }
    }
}
