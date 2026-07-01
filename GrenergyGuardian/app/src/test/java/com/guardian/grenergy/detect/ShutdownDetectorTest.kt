package com.guardian.grenergy.detect

import com.guardian.grenergy.protocol.BmsStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ShutdownDetectorTest {

    private fun status(discharge: Boolean, locked: Boolean = false) = BmsStatus(
        totalVoltage = 48.0, current = -5.0, soc = 60, remainingCapacity = 20.0, cycles = 3,
        chargeMosOn = true, dischargeMosOn = discharge,
        protectionBits = if (locked) (1 shl 12) else 0,
        cellCount = 13, temperaturesC = listOf(25.0)
    )

    @Test fun parkedSwitchOffIsNotAnIncident() {
        val d = ShutdownDetector()
        var t = 0L
        assertNull(d.onSample(status(discharge = true), 0.0, t)); t += 1000
        // Discharge turned off while stationary (speed 0) -> normal, no alarm.
        assertNull(d.onSample(status(discharge = false), 0.0, t))
    }

    @Test fun dischargeCutWhileMovingIsAnIncident() {
        val d = ShutdownDetector()
        var t = 0L
        // Build up motion first.
        assertNull(d.onSample(status(discharge = true), 25.0, t)); t += 1000
        assertNull(d.onSample(status(discharge = true), 25.0, t)); t += 1000
        // Now discharge is cut while moving -> incident.
        val trig = d.onSample(status(discharge = false), 25.0, t)
        assertNotNull(trig); trig!!
        assertEquals(true, trig.critical)
    }

    @Test fun softwareLockIsAlwaysFlagged() {
        val d = ShutdownDetector()
        var t = 0L
        assertNull(d.onSample(status(discharge = true, locked = false), 0.0, t)); t += 1000
        val trig = d.onSample(status(discharge = true, locked = true), 0.0, t)
        assertNotNull("software lock must be reported even when parked", trig)
    }

    @Test fun incidentFiresOnceUntilRearmed() {
        val d = ShutdownDetector()
        var t = 0L
        d.onSample(status(discharge = true), 25.0, t); t += 1000
        assertNotNull(d.onSample(status(discharge = false), 25.0, t)); t += 1000
        // Same continued off-state must not spam a second incident.
        assertNull(d.onSample(status(discharge = false), 25.0, t)); t += 1000
        // Power returns...
        d.onSample(status(discharge = true), 25.0, t); t += 1000
        // ...then cut again -> new incident.
        assertNotNull(d.onSample(status(discharge = false), 25.0, t))
    }
}
