package com.gahmed.adshield.core

class Question(val name: String, val type: Int, val cls: Int, val end: Int)

/** Just enough of the DNS wire format: read the question, answer "blocked", inspect a reply. */
object Dns {
    const val A = 1
    const val CNAME = 5
    const val AAAA = 28
    const val OPT = 41

    const val NOERROR = 0
    const val SERVFAIL = 2
    const val NXDOMAIN = 3

    const val BLOCK_TTL = 10
    private const val HEADER = 12

    private class Record(val type: Int, val ttl: Long, val ttlOffset: Int, val data: Int, val end: Int)

    fun question(m: ByteArray): Question? {
        if (m.size < HEADER + 5 || u16(m, 4) != 1) return null
        if (u8(m, 2) and 0xF8 != 0) return null // a reply, or not a standard query
        val name = StringBuilder()
        var i = HEADER
        while (true) {
            if (i >= m.size) return null
            val length = u8(m, i++)
            if (length == 0) break
            if (length > 63 || i + length > m.size || name.length + length > 253) return null
            if (name.isNotEmpty()) name.append('.')
            for (j in i until i + length) name.append(lower(u8(m, j)))
            i += length
        }
        if (i + 4 > m.size) return null
        return Question(name.toString(), u16(m, i), u16(m, i + 2), i + 4)
    }

    fun blocked(query: ByteArray, q: Question): ByteArray {
        val addressSize = when (q.type) {
            A -> 4
            AAAA -> 16
            else -> return reply(query, q, NOERROR)
        }
        val head = reply(query, q, NOERROR)
        val out = head.copyOf(head.size + 12 + addressSize) // the address is left as all zeros
        put16(out, 6, 1)
        var i = head.size
        put16(out, i, 0xC000 or HEADER)
        i += 2
        put16(out, i, q.type)
        i += 2
        put16(out, i, q.cls)
        i += 2
        put16(out, i, 0)
        put16(out, i + 2, BLOCK_TTL)
        i += 4
        put16(out, i, addressSize)
        return out
    }

    /** A reply with no records. */
    fun reply(query: ByteArray, q: Question, code: Int): ByteArray {
        val out = query.copyOf(q.end)
        out[2] = (0x80 or (u8(query, 2) and 1)).toByte()
        out[3] = (0x80 or code).toByte()
        put16(out, 6, 0)
        put16(out, 8, 0)
        put16(out, 10, 0)
        return out
    }

    fun code(m: ByteArray): Int = u8(m, 3) and 15

    /** Whether [m] really answers [q]. */
    fun answers(m: ByteArray, query: ByteArray, q: Question): Boolean {
        if (m.size < q.end || u8(m, 2) and 0x80 == 0 || u16(m, 4) != 1) return false
        for (i in HEADER until q.end) {
            if (lower(u8(m, i)) != lower(u8(query, i))) return false
        }
        return true
    }

    /** The reply with this query's id and spelling of the name (some clients randomise the case). */
    fun forQuery(m: ByteArray, query: ByteArray, q: Question, elapsedSeconds: Long = 0): ByteArray {
        val out = m.copyOf()
        out[0] = query[0]
        out[1] = query[1]
        query.copyInto(out, HEADER, HEADER, q.end)
        if (elapsedSeconds > 0) {
            val count = u16(out, 6) + u16(out, 8)
            for (rec in records(out, q, count)) {
                if (rec.type == OPT) continue
                val ttl = (rec.ttl - elapsedSeconds).coerceAtLeast(1L)
                put16(out, rec.ttlOffset, (ttl ushr 16).toInt() and 0xFFFF)
                put16(out, rec.ttlOffset + 2, ttl.toInt() and 0xFFFF)
            }
        }
        return out
    }

    /** Names this reply redirects to. Trackers hide behind these. */
    fun cnames(m: ByteArray, q: Question): List<String> =
        records(m, q, u16(m, 6)).filter { it.type == CNAME }.mapNotNull { readName(m, it.data) }

    fun shortestTtl(m: ByteArray, q: Question): Long? =
        records(m, q, u16(m, 6)).filter { it.type != OPT }.minOfOrNull { it.ttl }

    /**
     * Replies can't be retried over TCP here, so an oversized one keeps as many answers as fit.
     * Compression pointers only point backwards, so a cut at a record boundary stays valid.
     */
    fun fit(m: ByteArray, q: Question, limit: Int): ByteArray {
        if (m.size <= limit) return m
        val answerCount = u16(m, 6)
        val kept = records(m, q, answerCount).takeWhile { it.end <= limit }
        val out = m.copyOf(kept.lastOrNull()?.end ?: q.end)
        put16(out, 6, kept.size)
        put16(out, 8, 0)
        put16(out, 10, 0)
        if (answerCount > 0 && kept.isEmpty()) out[3] = (0x80 or SERVFAIL).toByte()
        return out
    }

    private fun records(m: ByteArray, q: Question, count: Int): List<Record> {
        val out = ArrayList<Record>()
        var i = q.end
        for (n in 0 until count) {
            i = skipName(m, i) ?: break
            if (i + 10 > m.size) break
            val ttl = (u16(m, i + 4).toLong() shl 16) or u16(m, i + 6).toLong()
            val end = i + 10 + u16(m, i + 8)
            if (end > m.size) break
            out += Record(u16(m, i), ttl, i + 4, i + 10, end)
            i = end
        }
        return out
    }

    private fun skipName(m: ByteArray, start: Int): Int? {
        var i = start
        while (i < m.size) {
            val length = u8(m, i)
            when {
                length == 0 -> return i + 1
                length >= 0xC0 -> return i + 2
                length > 63 -> return null
                else -> i += length + 1
            }
        }
        return null
    }

    private fun readName(m: ByteArray, start: Int): String? {
        val name = StringBuilder()
        var i = start
        var hops = 0
        while (i < m.size) {
            val length = u8(m, i)
            when {
                length == 0 -> return name.toString()
                length >= 0xC0 -> {
                    if (i + 1 >= m.size || ++hops > 16) return null
                    i = ((length and 0x3F) shl 8) or u8(m, i + 1)
                }
                length > 63 || i + 1 + length > m.size || name.length + length > 255 -> return null
                else -> {
                    if (name.isNotEmpty()) name.append('.')
                    for (j in i + 1..i + length) name.append(lower(u8(m, j)))
                    i += length + 1
                }
            }
        }
        return null
    }

    private fun lower(b: Int): Char = (if (b in 65..90) b + 32 else b).toChar()
}

internal fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

internal fun u16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)

internal fun put16(b: ByteArray, i: Int, v: Int) {
    b[i] = (v ushr 8).toByte()
    b[i + 1] = v.toByte()
}
