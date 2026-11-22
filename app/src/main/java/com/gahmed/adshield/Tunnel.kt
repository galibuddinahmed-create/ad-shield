package com.gahmed.adshield

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.gahmed.adshield.core.Packets
import com.gahmed.adshield.core.Resolver
import java.util.concurrent.Executor

/** Reads lookups from the tunnel and writes the replies back. Sleeps in poll() when there are none. */
class Tunnel(
    private val descriptor: ParcelFileDescriptor,
    private val resolver: Resolver,
    private val workers: Executor,
    private val lost: (Tunnel) -> Unit,
) {
    private val wake = Os.pipe()
    private val writeLock = Any()

    @Volatile
    private var closed = false

    fun start() {
        Thread(::loop, "adshield-tunnel").start()
    }

    fun close() {
        if (closed) return
        closed = true
        try {
            Os.write(wake[1], byteArrayOf(1), 0, 1)
        } catch (e: Exception) {
            // already finished
        }
    }

    private fun loop() {
        try {
            val tun = StructPollfd().apply {
                fd = descriptor.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
            val stop = StructPollfd().apply {
                fd = wake[0]
                events = OsConstants.POLLIN.toShort()
            }
            val watched = arrayOf(tun, stop)
            val buffer = ByteArray(65_536)
            while (!closed) {
                try {
                    Os.poll(watched, -1)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue
                    throw e
                }
                if (closed) break
                val events = tun.revents.toInt()
                if (events and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL) != 0) break
                if (events and OsConstants.POLLIN == 0) continue
                val length = try {
                    Os.read(descriptor.fileDescriptor, buffer, 0, buffer.size)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue
                    throw e
                }
                if (length > 0) handle(buffer, length)
            }
        } catch (e: Exception) {
            if (!closed) Log.w(TAG, "tunnel stopped", e)
        }
        val unexpected = !closed
        synchronized(writeLock) {
            closed = true
            runCatching { descriptor.close() }
            for (end in wake) runCatching { Os.close(end) }
        }
        if (unexpected) lost(this)
    }

    private fun handle(buffer: ByteArray, length: Int) {
        val packet = Packets.parse(buffer, length) ?: return
        when {
            packet.protocol == Packets.TCP -> Packets.tcpRefusal(packet)?.let { write(it) }
            packet.destinationPort == 53 -> workers.execute {
                try {
                    resolver.answer(packet.udpPayload)?.let { write(Packets.udpReply(packet, it)) }
                } catch (e: Exception) {
                    Log.w(TAG, "lookup failed", e)
                }
            }
        }
    }

    private fun write(packet: ByteArray) {
        synchronized(writeLock) {
            if (closed) return
            try {
                Os.write(descriptor.fileDescriptor, packet, 0, packet.size)
            } catch (e: Exception) {
                Log.w(TAG, "reply not written: $e")
            }
        }
    }
}
