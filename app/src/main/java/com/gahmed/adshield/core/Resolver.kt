package com.gahmed.adshield.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** One lookup in, one reply out. No Android in here. */
class Resolver(
    private val policy: () -> Policy,
    private val forward: (ByteArray, Question) -> ByteArray?,
    private val record: (name: String, blocked: Boolean, reason: String?) -> Unit,
    private val clock: () -> Long,
) {
    private class Cached(
        val reply: ByteArray?,
        val blockedReason: String?,
        val storedAt: Long,
        val expires: Long,
    )

    private val cache = object : LinkedHashMap<String, Cached>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 3000
    }

    private val inFlight = HashMap<String, CompletableFuture<ByteArray?>>()

    @Volatile
    private var generation = 0

    fun clear() {
        generation++
        synchronized(cache) { cache.clear() }
    }

    fun answer(query: ByteArray): ByteArray? {
        val q = Dns.question(query) ?: return null
        // Firefox asks this before using its own DNS, which would go around the blocker.
        if (q.name == FIREFOX_CANARY) return Dns.reply(query, q, Dns.NXDOMAIN)

        val rules = policy()
        val decision = rules.inspect(q.name)
        if (decision.verdict == Verdict.BLOCK) return block(query, q, decision.reason)

        val key = "${q.name}/${q.type}/${q.cls}"
        val now = clock()
        val cached = synchronized(cache) { cache[key] }?.takeIf { it.expires > now }
        if (cached != null) {
            if (cached.blockedReason != null) return block(query, q, cached.blockedReason)
            val reply = cached.reply
            if (reply != null) {
                val elapsed = ((now - cached.storedAt) / 1000L).coerceAtLeast(0L)
                record(q.name, false, null)
                return Dns.fit(Dns.forQuery(reply, query, q, elapsed), q, MAX_REPLY)
            }
        }

        val startedIn = generation
        var mine: CompletableFuture<ByteArray?>? = null
        var shared: CompletableFuture<ByteArray?>? = null
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null) {
                shared = existing
            } else {
                mine = CompletableFuture<ByteArray?>().also { inFlight[key] = it }
            }
        }

        val response = if (mine != null) {
            val leader = mine!!
            try {
                forward(query, q)?.takeIf { Dns.answers(it, query, q) }
            } finally {
                synchronized(inFlight) {
                    if (inFlight[key] === leader) inFlight.remove(key)
                }
            }.also { leader.complete(it) }
        } else {
            try {
                shared!!.get(4, TimeUnit.SECONDS)
            } catch (_: Exception) {
                null
            }
        }

        if (response == null) {
            record(q.name, false, null)
            return Dns.reply(query, q, Dns.SERVFAIL)
        }

        if (decision.verdict == Verdict.PASS) {
            val blockedCname = Dns.cnames(response, q).firstOrNull { rules.decide(it) == Verdict.BLOCK }
            if (blockedCname != null) {
                val reason = "via $blockedCname"
                if (startedIn == generation) {
                    val ttl = Dns.shortestTtl(response, q)?.coerceIn(SHORT_CACHE, MAX_CACHE) ?: SHORT_CACHE
                    synchronized(cache) { cache[key] = Cached(null, reason, now, now + ttl * 1000) }
                }
                return block(query, q, reason)
            }
        }
        if (startedIn == generation) {
            val seconds = when (Dns.code(response)) {
                Dns.NOERROR -> Dns.shortestTtl(response, q)?.coerceAtMost(MAX_CACHE) ?: SHORT_CACHE
                Dns.NXDOMAIN -> SHORT_CACHE
                else -> 0L
            }
            if (seconds > 0) synchronized(cache) { cache[key] = Cached(response, null, now, now + seconds * 1000) }
        }
        record(q.name, false, null)
        return Dns.fit(Dns.forQuery(response, query, q, 0), q, MAX_REPLY)
    }

    private fun block(query: ByteArray, q: Question, reason: String?): ByteArray {
        record(q.name, true, reason)
        return Dns.blocked(query, q)
    }

    companion object {
        const val FIREFOX_CANARY = "use-application-dns.net"
        const val MAX_REPLY = 4096
        private const val MAX_CACHE = 300L
        private const val SHORT_CACHE = 10L
    }
}
