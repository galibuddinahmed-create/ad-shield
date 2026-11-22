package com.gahmed.adshield.core

/** One lookup in, one reply out. No Android in here. */
class Resolver(
    private val policy: () -> Policy,
    private val forward: (ByteArray, Question) -> ByteArray?,
    private val record: (name: String, blocked: Boolean) -> Unit,
    private val clock: () -> Long,
) {
    private class Cached(val reply: ByteArray, val expires: Long)

    private val cache = object : LinkedHashMap<String, Cached>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 3000
    }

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
        val verdict = rules.decide(q.name)
        if (verdict == Verdict.BLOCK) return block(query, q)

        val key = "${q.name}/${q.type}/${q.cls}"
        val now = clock()
        val cached = synchronized(cache) { cache[key] }?.takeIf { it.expires > now }
        val startedIn = generation
        val response = cached?.reply ?: forward(query, q)?.takeIf { Dns.answers(it, query, q) }
        if (response == null) {
            record(q.name, false)
            return Dns.reply(query, q, Dns.SERVFAIL)
        }

        if (verdict == Verdict.PASS && Dns.cnames(response, q).any { rules.decide(it) == Verdict.BLOCK }) {
            return block(query, q)
        }
        if (cached == null && startedIn == generation) {
            val seconds = when (Dns.code(response)) {
                Dns.NOERROR -> Dns.shortestTtl(response, q)?.coerceAtMost(MAX_CACHE) ?: SHORT_CACHE
                Dns.NXDOMAIN -> SHORT_CACHE
                else -> 0L
            }
            if (seconds > 0) synchronized(cache) { cache[key] = Cached(response, now + seconds * 1000) }
        }
        record(q.name, false)
        return Dns.fit(Dns.forQuery(response, query, q), q, MAX_REPLY)
    }

    private fun block(query: ByteArray, q: Question): ByteArray {
        record(q.name, true)
        return Dns.blocked(query, q)
    }

    companion object {
        const val FIREFOX_CANARY = "use-application-dns.net"
        const val MAX_REPLY = 4096
        private const val MAX_CACHE = 60L
        private const val SHORT_CACHE = 10L
    }
}
