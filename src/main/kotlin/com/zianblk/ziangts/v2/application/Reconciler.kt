package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.OfferBook
import com.zianblk.ziangts.v2.port.*
import org.slf4j.LoggerFactory
import java.util.UUID

private val LOG = LoggerFactory.getLogger("Zian GTS")

/**
 * Runs when a player connects, before they can act. Only entries of a previous session that did not stop cleanly
 * are checked against the player's real store by Pokemon UUID; entries of this session are simply closed.
 * Every step is idempotent: a crash in the middle leaves entries open and the next connection finishes the job.
 */
class Reconciler(
    private val ledger: ReconciliationPort,
    private val pokemon: PokemonPort,
    private val offers: OfferBook,
    private val notify: (Outcome) -> Unit = {},
    private val windowMs: () -> Long = { 60_000 },
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class Action { DUPLICATE_REMOVED, REDELIVERED, REDELIVERY_PENDING }
    data class Outcome(val player: UUID, val pokemon: UUID, val species: String?, val action: Action)

    private val queue = ArrayDeque<UUID>()
    private val queued = HashSet<UUID>()

    /** Server thread, on connect: free when the player has no open entries; otherwise queued for [processQueue]. */
    fun enqueue(player: UUID): Boolean {
        if (!ledger.hasOpen(player) || !queued.add(player)) return false
        queue.addLast(player)
        return true
    }

    /** True while the player's check is still queued: the market answers "checking" meanwhile. */
    fun isPending(player: UUID): Boolean = player in queued

    /** At most [max] players per call (one call per tick). Offline players keep their entries for the next connection. */
    fun processQueue(max: Int, isOnline: (UUID) -> Boolean): Int {
        var done = 0
        while (done < max && queue.isNotEmpty()) {
            val player = queue.removeFirst()
            queued.remove(player)
            if (!isOnline(player)) continue
            onLogin(player)
            done++
        }
        return done
    }

    /**
     * Entries of this session are only worth keeping until Cobblemon has surely saved (2 save intervals, at least 60 s).
     * After that a crash cannot tell "unsaved" from "released or traded since", so they are closed. Small batches per call.
     */
    fun sweepOld(batch: Int = 50): Int {
        val old = ledger.expiredCurrent(clock() - windowMs(), batch)
        if (old.isEmpty()) return 0
        ledger.closeAll(old.map { it.seq })
        return old.size
    }

    fun onLogin(player: UUID): List<Outcome> {
        if (!ledger.hasOpen(player)) return emptyList()
        val result = mutableListOf<Outcome>()
        val toClose = mutableListOf<Long>()
        for (entry in ledger.openFor(player).sortedByDescending { it.seq }) {
            try {
                if (entry.session == ledger.session) { toClose += entry.seq; continue }
                val outcome = handle(entry, toClose)
                if (outcome != null) { result += outcome; notify(outcome) }
            } catch (error: Exception) {
                LOG.error("[ZIAN-AUDIT] reconciliation of {} for player {} failed; the entry stays open", entry.pokemon, player, error)
            }
        }
        /* One append-only write per player. A crash before it re-runs the checks, which are idempotent. */
        try { ledger.closeAll(toClose) } catch (error: Exception) { LOG.error("[ZIAN-AUDIT] could not close reconciliation entries of {}", player, error) }
        return result
    }

    private fun handle(e: ReconcileEntry, toClose: MutableList<Long>): Outcome? {
        val later = ledger.later(e).filter { it.ticket != e.ticket }
        val inStore = pokemon.owns(e.player, e.pokemon)
        when (e.kind) {
            ReconcileKind.REMOVED -> {
                /* Bought back by the same player (A sold, B resold, A bought again): the newest movement says it is legitimately theirs. */
                val boughtBack = later.maxByOrNull { it.seq }?.let { it.kind == ReconcileKind.DELIVERED && it.player == e.player } == true
                val duplicate = inStore && !boughtBack && (offers.containsPokemon(e.pokemon) || later.any { it.player != e.player })
                if (!duplicate) { toClose += e.seq; return null }
                when (val r = pokemon.removeAnywhere(e.ticket, e.player, e.pokemon)) {
                    PokemonMutation.Applied -> {
                        LOG.warn("[ZIAN-AUDIT] duplicate Pokemon {} removed from player {} after a crash (ticket {})", e.pokemon, e.player, e.ticket)
                        toClose += e.seq
                        return Outcome(e.player, e.pokemon, null, Action.DUPLICATE_REMOVED)
                    }
                    else -> { LOG.error("[ZIAN-AUDIT] could not remove duplicate {} from {}: {}", e.pokemon, e.player, r); return null }
                }
            }
            ReconcileKind.DELIVERED -> {
                val envelope = e.envelope
                if (inStore || envelope == null || offers.containsPokemon(e.pokemon) || later.isNotEmpty()) { toClose += e.seq; return null }
                val fresh = ledger.open(e.player, e.pokemon, e.ticket, ReconcileKind.DELIVERED, envelope)
                return when (val r = pokemon.deliver(e.ticket, e.player, envelope)) {
                    PokemonMutation.Applied -> {
                        toClose += e.seq
                        LOG.warn("[ZIAN-AUDIT] Pokemon {} re-delivered to player {} after a crash (ticket {})", e.pokemon, e.player, e.ticket)
                        Outcome(e.player, e.pokemon, envelope.species, Action.REDELIVERED)
                    }
                    else -> {
                        ledger.close(fresh)
                        LOG.warn("[ZIAN-AUDIT] re-delivery of {} to {} is pending: {}", e.pokemon, e.player, r)
                        Outcome(e.player, e.pokemon, envelope.species, Action.REDELIVERY_PENDING)
                    }
                }
            }
        }
    }
}
