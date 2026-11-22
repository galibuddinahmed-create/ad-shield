package com.gahmed.adshield.core

/** The few IPv4 packets that reach the tunnel: DNS over UDP, and TCP probes that get refused. */
object Packets {
    const val TCP = 6
    const val UDP = 17

    private const val IP = 20
    private const val FIN = 0x01
    private const val SYN = 0x02
    private const val RST = 0x04
    private const val ACK = 0x10

    class Packet(val bytes: ByteArray, val header: Int, val protocol: Int) {
        val sourcePort get() = u16(bytes, header)
        val destinationPort get() = u16(bytes, header + 2)
        val udpPayload: ByteArray get() = bytes.copyOfRange(header + 8, bytes.size)
    }

    fun parse(buffer: ByteArray, length: Int): Packet? {
        if (length < IP || u8(buffer, 0) ushr 4 != 4) return null
        val header = (u8(buffer, 0) and 15) * 4
        val total = u16(buffer, 2)
        if (header < IP || total > length || u16(buffer, 6) and 0x3FFF != 0) return null
        val protocol = u8(buffer, 9)
        val smallest = when (protocol) {
            UDP -> 8
            TCP -> 20
            else -> return null
        }
        if (total < header + smallest) return null
        return Packet(buffer.copyOf(total), header, protocol)
    }

    fun udpReply(request: Packet, payload: ByteArray): ByteArray {
        val out = replyHeader(request, UDP, 8 + payload.size)
        put16(out, IP, request.destinationPort)
        put16(out, IP + 2, request.sourcePort)
        put16(out, IP + 4, 8 + payload.size)
        payload.copyInto(out, IP + 8)
        val checksum = transportChecksum(out, UDP)
        put16(out, IP + 6, if (checksum == 0) 0xFFFF else checksum)
        return out
    }

    /**
     * Android's "Automatic" Private DNS first probes TCP 853. Refusing at once keeps it on plain DNS;
     * silence would make it wait and retry. Returns null for a packet that is itself a reset.
     */
    fun tcpRefusal(request: Packet): ByteArray? {
        val b = request.bytes
        val t = request.header
        val flags = u8(b, t + 13)
        if (flags and RST != 0) return null
        val out = replyHeader(request, TCP, 20)
        put16(out, IP, request.destinationPort)
        put16(out, IP + 2, request.sourcePort)
        out[IP + 12] = 0x50
        if (flags and ACK != 0) {
            b.copyInto(out, IP + 4, t + 8, t + 12)
            out[IP + 13] = RST.toByte()
        } else {
            var next = (u16(b, t + 4).toLong() shl 16) or u16(b, t + 6).toLong()
            next += (b.size - t - (u8(b, t + 12) ushr 4) * 4).coerceAtLeast(0)
            if (flags and SYN != 0) next++
            if (flags and FIN != 0) next++
            put16(out, IP + 8, (next ushr 16).toInt() and 0xFFFF)
            put16(out, IP + 10, next.toInt() and 0xFFFF)
            out[IP + 13] = (RST or ACK).toByte()
        }
        put16(out, IP + 16, transportChecksum(out, TCP))
        return out
    }

    private fun replyHeader(request: Packet, protocol: Int, length: Int): ByteArray {
        val out = ByteArray(IP + length)
        out[0] = 0x45
        put16(out, 2, out.size)
        put16(out, 6, 0x4000) // don't fragment
        out[8] = 64
        out[9] = protocol.toByte()
        request.bytes.copyInto(out, 12, 16, 20)
        request.bytes.copyInto(out, 16, 12, 16)
        put16(out, 10, fold(sum(out, 0, IP)))
        return out
    }

    private fun transportChecksum(packet: ByteArray, protocol: Int): Int =
        fold(sum(packet, 12, 20) + protocol + (packet.size - IP) + sum(packet, IP, packet.size))

    private fun sum(b: ByteArray, from: Int, to: Int): Long {
        var total = 0L
        var i = from
        while (i + 1 < to) {
            total += u16(b, i)
            i += 2
        }
        if (i < to) total += u8(b, i) shl 8
        return total
    }

    private fun fold(value: Long): Int {
        var s = value
        while (s > 0xFFFF) s = (s and 0xFFFF) + (s ushr 16)
        return (s.inv() and 0xFFFF).toInt()
    }
}
