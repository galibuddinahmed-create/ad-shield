package com.gahmed.adshield.core

/**
 * When may the blocker take Android's single VPN slot?
 *
 * Asking for the slot (VpnService.prepare) silently disconnects whichever VPN holds it. So the answer
 * must be "no" while a VPN runs, while one may still be connecting, and through short reconnect gaps.
 */
object Handover {
    /** After another app took the slot: time for it to finish connecting. */
    const val CONNECTING_MS = 180_000L

    /** After the other VPN went away: it may only be switching server. */
    const val GAP_MS = 30_000L

    /** The tunnel died with no word from Android; a takeover notice is usually right behind. */
    const val LOST_MS = 15_000L

    const val MAX_PAUSE_MS = 3_600_000L

    enum class Step { OFF, PAUSED, RUNNING, YIELD, TAKE_SLOT }

    class Decision(val step: Step, val recheckIn: Long? = null)

    fun decide(
        enabled: Boolean,
        running: Boolean,
        otherVpn: Boolean,
        pausedUntil: Long,
        holdUntil: Long,
        now: Long,
    ): Decision = when {
        !enabled -> Decision(Step.OFF)
        // The upper limits guard against the clock being set back, which would otherwise wait for ever.
        pausedUntil - now in 1..MAX_PAUSE_MS -> Decision(Step.PAUSED, pausedUntil - now)
        running -> Decision(Step.RUNNING)
        otherVpn -> Decision(Step.YIELD)
        holdUntil - now in 1..CONNECTING_MS -> Decision(Step.YIELD, holdUntil - now)
        else -> Decision(Step.TAKE_SLOT)
    }
}
