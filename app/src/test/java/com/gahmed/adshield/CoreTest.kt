package com.gahmed.adshield

import com.gahmed.adshield.core.Dns
import com.gahmed.adshield.core.Handover
import com.gahmed.adshield.core.Handover.Step
import com.gahmed.adshield.core.Packets
import com.gahmed.adshield.core.Policy
import com.gahmed.adshield.core.Resolver
import com.gahmed.adshield.core.RuleList
import com.gahmed.adshield.core.Verdict
import com.gahmed.adshield.core.VpnConfig
import com.gahmed.adshield.core.VpnEndpoint
import com.gahmed.adshield.core.put16
import com.gahmed.adshield.core.u16
import com.gahmed.adshield.core.u8
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun encode(name: String): ByteArray {
    val out = ByteArrayOutputStream()
    for (label in name.split('.')) {
        out.write(label.length)
        out.write(label.toByteArray())
    }
    out.write(0)
    return out.toByteArray()
}

private fun query(name: String, type: Int = Dns.A, id: Int = 0x1234): ByteArray {
    val header = ByteArray(12)
    put16(header, 0, id)
    put16(header, 2, 0x0100)
    put16(header, 4, 1)
    val tail = ByteArray(4)
    put16(tail, 0, type)
    put16(tail, 2, 1)
    return header + encode(name) + tail
}

private fun record(type: Int, ttl: Int, data: ByteArray): ByteArray {
    val head = ByteArray(12)
    put16(head, 0, 0xC00C)
    put16(head, 2, type)
    put16(head, 4, 1)
    put16(head, 8, ttl)
    put16(head, 10, data.size)
    return head + data
}

private fun response(query: ByteArray, vararg records: ByteArray): ByteArray {
    val out = query.copyOf()
    put16(out, 2, 0x8180)
    put16(out, 6, records.size)
    return records.fold(out) { all, next -> all + next }
}

/** Adds up to 0xFFFF when a checksum is right. */
private fun total(vararg parts: ByteArray): Long {
    var all = 0L
    for (part in parts) {
        for (i in part.indices) all += if (i % 2 == 0) (u8(part, i) shl 8).toLong() else u8(part, i).toLong()
    }
    while (all > 0xFFFF) all = (all and 0xFFFF) + (all ushr 16)
    return all
}

private fun packet(protocol: Int, body: ByteArray): ByteArray {
    val out = ByteArray(20) + body
    out[0] = 0x45
    put16(out, 2, out.size)
    out[9] = protocol.toByte()
    byteArrayOf(10, 111, 222.toByte(), 1, 10, 111, 222.toByte(), 2).copyInto(out, 12)
    return out
}

private fun assertChecksums(out: ByteArray) {
    assertEquals(0xFFFFL, total(out.copyOf(20)))
    val length = out.size - 20
    val pseudo = out.copyOfRange(12, 20) + byteArrayOf(0, out[9], (length shr 8).toByte(), length.toByte())
    assertEquals(0xFFFFL, total(pseudo, out.copyOfRange(20, out.size)))
}

class DnsTest {
    @Test
    fun readsTheNameInLowerCase() {
        val q = Dns.question(query("Ads.Example.COM", Dns.AAAA))!!
        assertEquals("ads.example.com", q.name)
        assertEquals(Dns.AAAA, q.type)
    }

    @Test
    fun blockedAddressesAreAllZero() {
        for ((type, size) in listOf(Dns.A to 4, Dns.AAAA to 16)) {
            val query = query("ads.example.com", type)
            val q = Dns.question(query)!!
            val out = Dns.blocked(query, q)
            assertEquals(0x1234, u16(out, 0))
            assertEquals(1, u16(out, 6))
            assertEquals(Dns.NOERROR, Dns.code(out))
            assertEquals(Dns.BLOCK_TTL.toLong(), Dns.shortestTtl(out, q))
            assertEquals(size, u16(out, out.size - size - 2))
            assertArrayEquals(ByteArray(size), out.copyOfRange(out.size - size, out.size))
        }
    }

    @Test
    fun blockedOtherTypesHaveNoRecords() {
        val query = query("ads.example.com", 65)
        val out = Dns.blocked(query, Dns.question(query)!!)
        assertEquals(query.size, out.size)
        assertEquals(0, u16(out, 6))
    }

    @Test
    fun findsCompressedCnames() {
        val query = query("www.shop.com")
        val pointer = byteArrayOf(5) + "track".toByteArray() + byteArrayOf(0xC0.toByte(), 16)
        val out = response(query, record(Dns.CNAME, 300, pointer))
        assertEquals(listOf("track.shop.com"), Dns.cnames(out, Dns.question(query)!!))
    }

    @Test
    fun oversizedRepliesKeepWholeRecords() {
        val query = query("big.example.com")
        val q = Dns.question(query)!!
        val out = Dns.fit(response(query, *Array(100) { record(Dns.A, 60, ByteArray(4)) }), q, 512)
        assertTrue(out.size <= 512)
        assertEquals(query.size + u16(out, 6) * 16, out.size)
    }

    @Test
    fun oversizedZeroAnswerReplyKeepsRcode() {
        val qBytes = query("missing.example.com")
        val q = Dns.question(qBytes)!!
        val authority = record(Dns.A, 60, ByteArray(100))
        val raw = response(qBytes)
        put16(raw, 2, 0x8180 or Dns.NXDOMAIN)
        put16(raw, 8, 1)
        val oversized = raw + authority
        val out = Dns.fit(oversized, q, 64)
        assertEquals(Dns.NXDOMAIN, Dns.code(out))
    }

    @Test
    fun cachedReplyDecaysTtl() {
        val qBytes = query("example.com")
        val q = Dns.question(qBytes)!!
        val raw = response(qBytes, record(Dns.A, 120, byteArrayOf(1, 2, 3, 4)))
        val decayed = Dns.forQuery(raw, qBytes, q, elapsedSeconds = 45)
        assertEquals(75L, Dns.shortestTtl(decayed, q))
        val floored = Dns.forQuery(raw, qBytes, q, elapsedSeconds = 200)
        assertEquals(1L, Dns.shortestTtl(floored, q))
    }

    @Test
    fun junkNeverThrows() {
        val random = Random(22)
        val good = response(query("a.example.com"), record(Dns.CNAME, 60, encode("b.example.com")))
        repeat(100_000) {
            val junk = if (it % 2 == 0) random.nextBytes(random.nextInt(0, 90)) else good.copyOf(random.nextInt(0, good.size + 1))
            if (it % 4 == 1 && junk.isNotEmpty()) junk[random.nextInt(junk.size)] = random.nextInt().toByte()
            Dns.question(junk)?.let { q -> Dns.blocked(junk, q) }
            val original = query("a.example.com")
            val q = Dns.question(original)!!
            if (Dns.answers(junk, original, q)) {
                Dns.cnames(junk, q)
                Dns.shortestTtl(junk, q)
                Dns.fit(junk, q, 20)
            }
            Packets.parse(junk, junk.size)
        }
    }
}

class PacketsTest {
    @Test
    fun udpRepliesGoBackWithGoodChecksums() {
        for (size in 30..33) {
            val body = ByteArray(8) + query("example.com")
            put16(body, 0, 40000)
            put16(body, 2, 53)
            put16(body, 4, body.size)
            val bytes = packet(Packets.UDP, body)
            val request = Packets.parse(bytes, bytes.size)!!
            val payload = ByteArray(size) { (it * 37).toByte() }
            val out = Packets.udpReply(request, payload)
            assertEquals(53, u16(out, 20))
            assertEquals(40000, u16(out, 22))
            assertArrayEquals(bytes.copyOfRange(12, 16), out.copyOfRange(16, 20))
            assertArrayEquals(payload, out.copyOfRange(28, out.size))
            assertChecksums(out)
        }
    }

    @Test
    fun connectionAttemptsAreRefused() {
        val syn = ByteArray(20)
        put16(syn, 0, 41000)
        put16(syn, 2, 853)
        put16(syn, 4, 0x1111)
        put16(syn, 6, 0xFFFF)
        syn[12] = 0x50
        syn[13] = 0x02
        val bytes = packet(Packets.TCP, syn)
        val out = Packets.tcpRefusal(Packets.parse(bytes, bytes.size)!!)!!
        assertEquals(0x14, u8(out, 33))
        assertEquals(0x1112, u16(out, 28)) // acknowledges sequence + 1, with the carry
        assertEquals(0, u16(out, 30))
        assertChecksums(out)
        assertNull(Packets.tcpRefusal(Packets.parse(out, out.size)!!))
    }
}

class RulesTest {
    private val first = RuleList.parse(
        sequenceOf("# comment", "doubleclick.net", "metrics.shop.com", "ntfy.sh")
    )
    private val second = RuleList.parse(
        sequenceOf(
            "! comment", "||ads.example.org^", "@@||ok.ads.example.org^|", "@@||doubleclick.net^",
            "||typed.example.org^\$dnstype=AAAA", "||part*.example.org^",
        )
    )

    private fun policy(allowed: Set<String> = emptySet(), blocked: Set<String> = emptySet()) =
        Policy(listOf(first, second), allowed, blocked)

    @Test
    fun aRuleCoversSubdomainsOnly() {
        assertEquals(Verdict.BLOCK, policy().decide("a.b.doubleclick.net"))
        assertEquals(Verdict.BLOCK, policy().decide("ads.example.org"))
        assertEquals(Verdict.PASS, policy().decide("notdoubleclick.net"))
        assertEquals(Verdict.PASS, policy().decide("example.org"))
        assertEquals(Verdict.PASS, policy().decide("typed.example.org"))
    }

    @Test
    fun exceptionsSoftenOnlyTheirOwnList() {
        assertEquals(Verdict.PASS, policy().decide("ok.ads.example.org"))
        assertEquals(Verdict.BLOCK, policy().decide("doubleclick.net"))
    }

    @Test
    fun myClosestRuleWins() {
        val rules = policy(allowed = setOf("good.bad.com", "doubleclick.net"), blocked = setOf("bad.com", "ntfy.sh"))
        assertEquals(Verdict.BLOCK, rules.decide("x.bad.com"))
        assertEquals(Verdict.ALLOW, rules.decide("good.bad.com"))
        assertEquals(Verdict.ALLOW, rules.decide("ad.doubleclick.net"))
        assertEquals(Verdict.BLOCK, rules.decide("ntfy.sh"))
    }

    @Test
    fun alarmsAreNeverBlockedByAList() {
        assertEquals(Verdict.ALLOW, policy().decide("ntfy.sh"))
    }

    @Test
    fun inspectReportsReasonsAndCustomParentRules() {
        val namedFirst = first.named("HaGeZi Pro")
        val rules = Policy(listOf(namedFirst), setOf("example.com"), setOf("bad.org"))
        val customAllow = rules.inspect("api.example.com")
        assertEquals(Verdict.ALLOW, customAllow.verdict)
        assertEquals("allowed via example.com", customAllow.reason)
        assertEquals("example.com" to true, rules.customRuleFor("api.example.com"))

        val listBlock = rules.inspect("ads.doubleclick.net")
        assertEquals(Verdict.BLOCK, listBlock.verdict)
        assertEquals("HaGeZi Pro", listBlock.reason)
        assertNull(rules.customRuleFor("ads.doubleclick.net"))
    }

    @Test
    fun savesAndLoads() {
        val out = ByteArrayOutputStream()
        second.save(out)
        val again = RuleList.load(ByteArrayInputStream(out.toByteArray()))!!
        assertTrue(again.blocks("x.ads.example.org"))
        assertFalse(again.blocks("ok.ads.example.org"))
    }
}

class ResolverTest {
    private var now = 0L
    private var forwarded = 0
    private val seen = mutableListOf<Triple<String, Boolean, String?>>()

    private fun resolver(policy: Policy, answer: (ByteArray) -> ByteArray?) =
        Resolver(
            { policy },
            { q, _ -> forwarded++; answer(q) },
            { name, blocked, reason -> seen += Triple(name, blocked, reason) },
            { now },
        )

    private val rules = Policy(listOf(RuleList.parse(sequenceOf("tracker.net")).named("TestList")), emptySet(), emptySet())

    @Test
    fun blockedNamesNeverLeaveThePhone() {
        val out = resolver(rules) { null }.answer(query("x.tracker.net"))!!
        assertEquals(0, forwarded)
        assertEquals(1, u16(out, 6))
        assertEquals(listOf(Triple("x.tracker.net", true, "TestList")), seen)
    }

    @Test
    fun trackersBehindAnAliasAreBlockedAndCached() {
        val r = resolver(rules) { response(it, record(Dns.CNAME, 300, encode("abc.tracker.net"))) }
        r.answer(query("metrics.shop.com"))
        r.answer(query("metrics.shop.com"))
        assertEquals(1, forwarded)
        assertEquals(
            listOf(
                Triple("metrics.shop.com", true, "via abc.tracker.net"),
                Triple("metrics.shop.com", true, "via abc.tracker.net"),
            ),
            seen,
        )
    }

    @Test
    fun cachesButKeepsEachQuerysIdAndSpelling() {
        val r = resolver(rules) { response(it, record(Dns.A, 300, byteArrayOf(1, 2, 3, 4))) }
        r.answer(query("example.com", id = 1))
        val second = query("eXample.com", id = 2)
        val out = r.answer(second)!!
        assertEquals(1, forwarded)
        assertEquals(2, u16(out, 0))
        assertArrayEquals(second.copyOfRange(12, second.size), out.copyOfRange(12, second.size))
        now += 301_000
        r.answer(query("example.com"))
        assertEquals(2, forwarded)
    }

    @Test
    fun concurrentIdenticalQueriesCoalesce() {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val r = resolver(rules) {
            started.countDown()
            release.await()
            response(it, record(Dns.A, 60, byteArrayOf(1, 2, 3, 4)))
        }
        val t1 = java.util.concurrent.FutureTask { r.answer(query("burst.example.com", id = 10)) }
        val t2 = java.util.concurrent.FutureTask { r.answer(query("burst.example.com", id = 11)) }
        Thread(t1).start()
        started.await()
        Thread(t2).start()
        Thread.sleep(50)
        release.countDown()
        val r1 = t1.get()!!
        val r2 = t2.get()!!
        assertEquals(1, forwarded)
        assertEquals(10, u16(r1, 0))
        assertEquals(11, u16(r2, 0))
    }

    @Test
    fun noUpstreamMeansServfail() {
        assertEquals(Dns.SERVFAIL, Dns.code(resolver(rules) { null }.answer(query("example.com"))!!))
    }

    @Test
    fun firefoxIsToldToUseTheSystemDns() {
        val out = resolver(rules) { null }.answer(query(Resolver.FIREFOX_CANARY))!!
        assertEquals(Dns.NXDOMAIN, Dns.code(out))
        assertEquals(0, forwarded)
    }
}

class HandoverTest {
    private val now = 10_000_000L

    private fun step(
        enabled: Boolean = true,
        running: Boolean = false,
        otherVpn: Boolean = false,
        paused: Long = 0,
        hold: Long = 0,
    ) = Handover.decide(enabled, running, otherVpn, paused, hold, now).step

    @Test
    fun neverTakesTheSlotFromARunningVpn() {
        for (hold in listOf(0L, now - 1, now + 1000)) assertEquals(Step.YIELD, step(otherVpn = true, hold = hold))
    }

    @Test
    fun waitsThroughConnectingAndGaps() {
        assertEquals(Step.YIELD, step(hold = now + Handover.CONNECTING_MS))
        assertEquals(Step.YIELD, step(hold = now + Handover.GAP_MS))
        assertEquals(Step.TAKE_SLOT, step(hold = now))
    }

    @Test
    fun pauseAndOffWin() {
        assertEquals(Step.OFF, step(enabled = false, running = true))
        assertEquals(Step.PAUSED, step(running = true, paused = now + 300_000))
        assertEquals(Step.RUNNING, step(running = true))
    }

    @Test
    fun aClockSetBackDoesNotWaitForEver() {
        assertEquals(Step.TAKE_SLOT, step(paused = now + 2 * Handover.MAX_PAUSE_MS, hold = now + 2 * Handover.CONNECTING_MS))
    }
}

class VpnConfigTest {
    @Test
    fun splitsRiseupCertBundle() {
        val bundle = """
            -----BEGIN RSA PRIVATE KEY-----
            LINE1
            LINE2
            -----END RSA PRIVATE KEY-----
            -----BEGIN CERTIFICATE-----
            CERT1
            -----END CERTIFICATE-----
        """.trimIndent()
        val (key, cert) = VpnConfig.splitPem(bundle)!!
        assertTrue(key.startsWith("-----BEGIN RSA PRIVATE KEY-----"))
        assertTrue(key.endsWith("-----END RSA PRIVATE KEY-----"))
        assertTrue(cert.startsWith("-----BEGIN CERTIFICATE-----"))
        assertTrue(cert.endsWith("-----END CERTIFICATE-----"))
    }

    @Test
    fun buildsAdblockAndVpnOnlyConfigs() {
        val eps = listOf(
            VpnEndpoint("51.15.9.205", 1194, "udp"),
            VpnEndpoint("51.158.144.31", 1194, "udp"),
        )
        val adblockCfg = VpnConfig.buildRiseupConfig(eps, "CA\nLINE", "CERT\nLINE", "KEY\nLINE", blockAds = true)
        assertTrue("\"type\": \"openvpn-client\"" in adblockCfg)
        assertTrue("\"remote_random\": false" in adblockCfg)
        assertFalse("\"cipher\":" in adblockCfg)
        assertTrue("\"10.111.222.1/30\"" in adblockCfg)
        assertTrue("\"mtu\": 1280" in adblockCfg)
        assertTrue("\"strategy\": \"ipv4_only\"" in adblockCfg)
        assertTrue("\"adshield-dns\"" in adblockCfg)
        assertTrue("\"vpn-dns-in\"" in adblockCfg)
        assertTrue("\"auto_detect_interface\": true" in adblockCfg)
        assertTrue("\"level\": \"error\"" in adblockCfg)
        assertTrue("\"CA\\nLINE\"" in adblockCfg)
        assertTrue(adblockCfg.indexOf("51.15.9.205") < adblockCfg.indexOf("51.158.144.31"))
        val dnsInIdx = adblockCfg.indexOf("\"vpn-dns-in\"")
        val sniffIdx = adblockCfg.indexOf("\"action\": \"sniff\"")
        val hijackIdx = adblockCfg.indexOf("\"action\": \"hijack-dns\"")
        assertTrue(dnsInIdx in 0 until sniffIdx && sniffIdx < hijackIdx)

        val vpnOnlyCfg = VpnConfig.buildRiseupConfig(eps, "CA", "CERT", "KEY", blockAds = false)
        assertTrue("\"vpn-dns\"" in vpnOnlyCfg)
        assertTrue("\"vpn-dns-in\"" in vpnOnlyCfg)
        assertTrue("\"strategy\": \"ipv4_only\"" in vpnOnlyCfg)
    }
}
