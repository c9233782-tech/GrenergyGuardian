package com.guardian.grenergy.detect

import com.guardian.grenergy.protocol.BmsStatus

/**
 * Turns a stream of (BmsStatus, speed) samples into shutdown incidents.
 *
 * Core idea: cutting discharge while PARKED is normal (maintenance, storage).
 * Cutting discharge — or a remote software-lock landing — while the vehicle is
 * MOVING is the dangerous event that throws a rider. We therefore gate the
 * discharge alarm on recent motion, and always flag a software-lock.
 */
class ShutdownDetector(
    private val movingThresholdKmh: Double = 6.0,
    private val recentMotionWindowMs: Long = 8_000
) {
    data class Trigger(val reason: String, val movingKmh: Double, val critical: Boolean)

    private var prevDischargeOn: Boolean? = null
    private var prevLocked = false
    private var dischargeOffReported = false
    private var lockReported = false

    // Rolling record of recent speeds so a momentary GPS "0" doesn't hide real motion.
    private val recentSpeeds = ArrayDeque<Pair<Long, Double>>()

    private fun recentMaxKmh(nowMs: Long): Double {
        while (recentSpeeds.isNotEmpty() && nowMs - recentSpeeds.first().first > recentMotionWindowMs) {
            recentSpeeds.removeFirst()
        }
        return recentSpeeds.maxOfOrNull { it.second } ?: 0.0
    }

    /** Feed one sample. Returns a Trigger when a new dangerous event is detected, else null. */
    fun onSample(status: BmsStatus, speedKmh: Double, nowMs: Long): Trigger? {
        recentSpeeds.addLast(nowMs to speedKmh)
        val moving = recentMaxKmh(nowMs)
        val isMoving = moving >= movingThresholdKmh

        var trigger: Trigger? = null

        // 1) Remote software lock landed (the lender/attacker "lock battery" command).
        if (status.softwareLocked && !prevLocked && !lockReported) {
            trigger = Trigger(
                reason = if (isMoving) "SOFTWARE_LOCK applied while moving" else "SOFTWARE_LOCK applied",
                movingKmh = moving,
                critical = isMoving
            )
            lockReported = true
        }
        if (!status.softwareLocked) lockReported = false

        // 2) Discharge MOSFET turned off (motor power cut).
        val dischargeOff = !status.dischargeMosOn
        val transitionedOff = (prevDischargeOn == true) && dischargeOff
        val firstSeenOffWhileMoving = (prevDischargeOn == null) && dischargeOff && isMoving

        if (trigger == null && dischargeOff && isMoving && !dischargeOffReported &&
            (transitionedOff || firstSeenOffWhileMoving)
        ) {
            trigger = Trigger(
                reason = "DISCHARGE_MOSFET_OFF while moving (motor power cut)",
                movingKmh = moving,
                critical = true
            )
            dischargeOffReported = true
        }
        if (!dischargeOff) dischargeOffReported = false   // re-arm once power returns

        prevDischargeOn = status.dischargeMosOn
        prevLocked = status.softwareLocked
        return trigger
    }

    fun reset() {
        prevDischargeOn = null
        prevLocked = false
        dischargeOffReported = false
        lockReported = false
        recentSpeeds.clear()
    }
}
