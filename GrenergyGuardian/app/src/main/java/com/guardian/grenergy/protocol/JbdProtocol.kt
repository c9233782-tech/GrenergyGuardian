package com.guardian.grenergy.protocol

/**
 * Read-only decoder for the Grenergy / JBD (Jiabaida) "Xiaoxiang" smart-BMS BLE protocol.
 *
 * This code ONLY builds the standard "read basic info" request and PARSES the reply.
 * It deliberately contains NO write/lock/password commands — this app is a passive
 * watchdog, not a tool to control anyone's battery.
 *
 * Frame format (reversed from the official app's own parser):
 *   Request : DD  A5  <reg>  00  <chkHi> <chkLo>  77
 *   Reply   : DD  <reg>  <status>  <len>  <payload...>  <chkHi> <chkLo>  77
 *
 * Basic-info register = 0x03. The two safety-critical fields in its payload:
 *   payload[20] = fetState  -> bit0 charge MOSFET, bit1 discharge MOSFET
 *   payload[16..17] = protection bitmap; bit 12 = software_lock_mos (the remote "lock")
 */
object JbdProtocol {

    const val START: Byte = 0xDD.toByte()
    const val END: Byte = 0x77.toByte()
    const val READ: Byte = 0xA5.toByte()
    const val REG_BASIC_INFO: Byte = 0x03

    /** The exact bytes the official app sends to poll live data: DD A5 03 00 FF FD 77 */
    val REQUEST_BASIC_INFO: ByteArray = buildReadRequest(REG_BASIC_INFO)

    /** Build a read request for any register (checksum matches the app's algorithm). */
    fun buildReadRequest(reg: Byte): ByteArray {
        val content = ByteArray(0)
        val chk = checksum(reg, content)
        return byteArrayOf(START, READ, reg, 0x00, chk[0], chk[1], END)
    }

    /** checksum = ((~(sum(content) + len + reg)) + 1) as 16-bit big-endian. */
    private fun checksum(reg: Byte, content: ByteArray): ByteArray {
        var sum = 0
        for (b in content) sum += (b.toInt() and 0xFF)
        val v = ((sum + content.size + (reg.toInt() and 0xFF)).inv()) + 1
        return byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    }

    /** True if [frame] is a well-formed reply with a valid checksum and 0x77 terminator. */
    fun isValidReply(frame: ByteArray): Boolean {
        if (frame.size < 7) return false
        if (frame[0] != START || frame[frame.size - 1] != END) return false
        val len = frame[3].toInt() and 0xFF
        if (frame.size != len + 7) return false
        val reg = frame[1]
        val content = frame.copyOfRange(4, 4 + len)
        val chk = checksum(reg, content)
        return chk[0] == frame[frame.size - 3] && chk[1] == frame[frame.size - 2]
    }

    /** Parse a basic-info (0x03) reply. Returns null if it isn't a valid 0x03 frame. */
    fun parseBasicInfo(frame: ByteArray): BmsStatus? {
        if (!isValidReply(frame)) return null
        if (frame[1] != REG_BASIC_INFO) return null
        val statusByte = frame[2].toInt() and 0xFF
        if (statusByte != 0x00) return null            // 0x00 = OK, 0x80 = error
        val c = frame.copyOfRange(4, frame.size - 3)   // payload only
        if (c.size < 23) return null

        fun u8(i: Int) = c[i].toInt() and 0xFF
        fun s16(i: Int) = (c[i].toInt() shl 8) + u8(i + 1)   // hi byte signed, like the app

        val totalVoltage = s16(0) / 100.0
        val current = s16(2) / 100.0                   // negative = discharging
        var remainCap = s16(4) / 100.0
        val cycles = (u8(8) shl 8) + u8(9)
        val protectionBits = ((u8(16) shl 8) or u8(17)) // hi=c[16], lo=c[17]
        val soc = u8(19)
        val fet = u8(20)
        val cells = u8(21)
        val ntc = u8(22)

        val temps = ArrayList<Double>()
        for (i in 0 until ntc) {
            val off = 23 + i * 2
            if (off + 1 <= c.size - 1) {
                temps.add(((u8(off) * 256 + u8(off + 1)) - 2731) / 10.0)
            }
        }
        if (remainCap < 0) remainCap += 655.36

        return BmsStatus(
            totalVoltage = totalVoltage,
            current = current,
            soc = soc,
            remainingCapacity = remainCap,
            cycles = cycles,
            chargeMosOn = (fet and 0x01) == 0x01,
            dischargeMosOn = (fet and 0x02) == 0x02,
            protectionBits = protectionBits,
            cellCount = cells,
            temperaturesC = temps
        )
    }
}

/** A decoded snapshot of the battery's live state (read-only, never mutated by us). */
data class BmsStatus(
    val totalVoltage: Double,
    val current: Double,
    val soc: Int,
    val remainingCapacity: Double,
    val cycles: Int,
    val chargeMosOn: Boolean,
    val dischargeMosOn: Boolean,
    val protectionBits: Int,
    val cellCount: Int,
    val temperaturesC: List<Double>
) {
    /** protection bit 12 = software_lock_mos = the remote "lock battery" command took effect. */
    val softwareLocked: Boolean get() = (protectionBits and (1 shl 12)) != 0

    /** Human-readable list of any active protection flags (order = app's protectionTypes). */
    val activeProtections: List<String>
        get() {
            val names = listOf(
                "cell_over_voltage", "cell_under_voltage", "pack_over_voltage",
                "pack_under_voltage", "charge_over_temp", "charge_low_temp",
                "output_over_temp", "output_low_temp", "charge_over_current",
                "output_over_current", "discharge_protection", "ic_error",
                "SOFTWARE_LOCK_MOS", "charge_over_time"
            )
            return names.indices.filter { (protectionBits and (1 shl it)) != 0 }.map { names[it] }
        }

    override fun toString(): String =
        "V=%.2f I=%.2f SOC=%d%% chgMOS=%s dsgMOS=%s lock=%s prot=%s temps=%s"
            .format(totalVoltage, current, soc, chargeMosOn, dischargeMosOn,
                softwareLocked, activeProtections, temperaturesC)
}
