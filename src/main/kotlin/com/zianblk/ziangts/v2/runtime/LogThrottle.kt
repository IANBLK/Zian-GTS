package com.zianblk.ziangts.v2.runtime

/** Lets one log line per key through every [intervalMs]; denied or malformed packets cannot flood the log. */
class LogThrottle(private val intervalMs: Long = 10_000, private val maxKeys: Int = 256) {
    private val last = HashMap<String, Long>()

    @Synchronized
    fun allow(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val previous = last[key]
        if (previous != null && nowMs - previous in 0 until intervalMs) return false
        if (last.size >= maxKeys) last.values.removeIf { nowMs - it >= intervalMs || it > nowMs }
        if (last.size >= maxKeys) return false
        last[key] = nowMs
        return true
    }
}
