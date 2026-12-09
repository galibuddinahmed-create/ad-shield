package com.gahmed.adshield.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * One blocklist as sorted 64-bit hashes: about 2 MB for 284,000 domains, where strings would be 25 MB.
 * A rule covers the domain and everything under it. A list's exceptions only soften that list.
 */
class RuleList private constructor(
    private val block: LongArray,
    private val allow: LongArray,
    val name: String = "",
) {

    val size get() = block.size

    fun named(name: String): RuleList = RuleList(block, allow, name)

    fun blocks(name: String): Boolean = covers(block, name) && !covers(allow, name)

    private fun covers(set: LongArray, name: String): Boolean {
        if (set.isEmpty()) return false
        var from = 0
        while (true) {
            if (set.binarySearch(hash(name, from, name.length)) >= 0) return true
            from = name.indexOf('.', from) + 1
            if (from == 0) return false
        }
    }

    fun save(output: OutputStream) {
        val out = DataOutputStream(output)
        out.writeInt(MAGIC)
        out.writeInt(block.size)
        out.writeInt(allow.size)
        for (set in arrayOf(block, allow)) {
            val bytes = ByteBuffer.allocate(set.size * 8)
            bytes.asLongBuffer().put(set)
            out.write(bytes.array())
        }
        out.flush()
    }

    companion object {
        private const val MAGIC = 0x41445332
        private const val MOST = 3_000_000

        fun load(input: InputStream): RuleList? {
            val data = DataInputStream(input)
            if (data.readInt() != MAGIC) return null
            val blockSize = data.readInt()
            val allowSize = data.readInt()
            if (blockSize !in 1..MOST || allowSize !in 0..MOST) return null
            fun read(count: Int): LongArray {
                val bytes = ByteArray(count * 8)
                data.readFully(bytes)
                val values = LongArray(count)
                ByteBuffer.wrap(bytes).asLongBuffer().get(values)
                return values
            }
            return RuleList(read(blockSize), read(allowSize))
        }

        /** Reads plain domain lists and AdGuard-style lists. Rules needing more than a name are skipped. */
        fun parse(lines: Sequence<String>): RuleList {
            val block = Longs()
            val allow = Longs()
            for (raw in lines) {
                var s = raw.trim()
                if (s.isEmpty() || s[0] == '#' || s[0] == '!') continue
                val exception = s.startsWith("@@")
                if (exception) s = s.substring(2)
                s = s.removeSuffix("\$important").removeSuffix("|")
                if (s.startsWith("||") && s.endsWith("^")) {
                    s = s.substring(2, s.length - 1)
                } else if (exception && s.startsWith("|") && s.endsWith("^")) {
                    s = s.substring(1, s.length - 1)
                }
                s = s.lowercase()
                if (!isDomain(s)) continue
                (if (exception) allow else block).add(hash(s, 0, s.length))
            }
            return RuleList(block.sortedDistinct(), allow.sortedDistinct())
        }

        fun isDomain(s: String): Boolean {
            if (s.length !in 3..253 || '.' !in s) return false
            if (s.first() == '.' || s.last() == '.' || ".." in s) return false
            return s.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }
        }

        private fun hash(s: String, from: Int, to: Int): Long {
            var h = -3750763034362895579L // FNV-1a
            for (i in from until to) h = (h xor s[i].code.toLong()) * 1099511628211L
            return h
        }
    }

    private class Longs {
        private var items = LongArray(1024)
        private var count = 0

        fun add(value: Long) {
            if (count == items.size) items = items.copyOf(count * 2)
            items[count++] = value
        }

        fun sortedDistinct(): LongArray {
            items.sort(0, count)
            var kept = 0
            for (i in 0 until count) {
                if (kept == 0 || items[kept - 1] != items[i]) items[kept++] = items[i]
            }
            return items.copyOf(kept)
        }
    }
}
