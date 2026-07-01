package com.guardian.grenergy.protocol

/**
 * Reassembles BMS reply frames from the stream of small BLE notification packets.
 *
 * A frame is:  DD <reg> <status> <len> <payload[len]> <chk2> 77   (total = len + 7).
 * We buffer bytes, resync on the 0xDD start marker, and emit each complete frame.
 */
class FrameReassembler {
    private val buf = ArrayList<Byte>(64)

    /** Feed newly-received bytes; returns any complete frames now available. */
    fun feed(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (b in data) buf.add(b)

        while (true) {
            // Drop noise until the buffer starts at a frame header.
            while (buf.isNotEmpty() && buf[0] != JbdProtocol.START) buf.removeAt(0)
            if (buf.size < 4) break                      // need at least DD reg status len

            val len = buf[3].toInt() and 0xFF
            val total = len + 7
            if (len > 250) {                             // implausible length -> bad sync, skip
                buf.removeAt(0); continue
            }
            if (buf.size < total) break                  // wait for more packets

            val frame = ByteArray(total) { buf[it] }
            if (frame[total - 1] == JbdProtocol.END) {
                out.add(frame)
                repeat(total) { buf.removeAt(0) }
            } else {
                buf.removeAt(0)                          // misaligned -> resync
            }
        }
        // Guard against unbounded growth on persistent garbage.
        if (buf.size > 512) buf.clear()
        return out
    }

    fun reset() = buf.clear()
}
