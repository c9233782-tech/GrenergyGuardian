package com.guardian.grenergy.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JbdProtocolTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun requestBytesMatchOfficialApp() {
        // The official app polls live data with exactly: DD A5 03 00 FF FD 77
        assertEquals("DD A5 03 00 FF FD 77",
            JbdProtocol.REQUEST_BASIC_INFO.joinToString(" ") { "%02X".format(it) })
    }

    @Test fun parsesDischargeCutAndSoftwareLock() {
        // Synthetic "attack" frame: 48.0V, -5.0A, SOC 55%, charge MOSFET ON,
        // discharge MOSFET OFF (bit1=0), software_lock_mos set (protection bit12).
        val frame = hex(
            "DD 03 00 1B 12 C0 FE 0C 07 D0 27 10 00 05 2E C1 " +
            "00 00 00 00 10 00 20 37 01 0D 02 0B A5 0B A5 FA 2D 77"
        )
        assertTrue(JbdProtocol.isValidReply(frame))

        val s = JbdProtocol.parseBasicInfo(frame)
        assertNotNull(s); s!!
        assertEquals(48.0, s.totalVoltage, 1e-6)
        assertEquals(-5.0, s.current, 1e-6)
        assertEquals(55, s.soc)
        assertTrue(s.chargeMosOn)
        assertFalse("discharge MOSFET must read OFF", s.dischargeMosOn)
        assertTrue("software lock must be detected", s.softwareLocked)
        assertTrue(s.activeProtections.contains("SOFTWARE_LOCK_MOS"))
    }

    @Test fun rejectsCorruptedChecksum() {
        val bad = hex(
            "DD 03 00 1B 12 C0 FE 0C 07 D0 27 10 00 05 2E C1 " +
            "00 00 00 00 10 00 20 37 01 0D 02 0B A5 0B A5 00 00 77"
        )
        assertFalse(JbdProtocol.isValidReply(bad))
    }

    @Test fun reassemblerRebuildsFrameFromChunks() {
        val frame = hex(
            "DD 03 00 1B 12 C0 FE 0C 07 D0 27 10 00 05 2E C1 " +
            "00 00 00 00 10 00 20 37 01 0D 02 0B A5 0B A5 FA 2D 77"
        )
        val r = FrameReassembler()
        // Split into 20-byte BLE-sized packets.
        val first = frame.copyOfRange(0, 20)
        val second = frame.copyOfRange(20, frame.size)
        assertTrue(r.feed(first).isEmpty())          // incomplete so far
        val done = r.feed(second)
        assertEquals(1, done.size)
        assertTrue(done[0].contentEquals(frame))
    }
}
