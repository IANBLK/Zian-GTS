package com.zianblk.ziangts.v2.network

import java.util.UUID

/** At most one market page request per player every [minTicks] ticks; extra requests are dropped before touching the market. */
class PageRateLimiter(private val minTicks: Int = 5) {
    private val last = HashMap<UUID, Int>()

    fun allow(player: UUID, nowTick: Int): Boolean {
        val previous = last[player]
        if (previous != null && nowTick - previous in 0 until minTicks) return false
        if (last.size > 512) last.values.removeIf { nowTick - it > 200 || it > nowTick }
        last[player] = nowTick
        return true
    }
}
