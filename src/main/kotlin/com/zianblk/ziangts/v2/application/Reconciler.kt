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
    private val notify: (Outcome) -> Unit = {}
) {
    enum class Action { DUPLICATE_REMOVED, REDELIVERED, REDELIVERY_PENDING }
    data class Outcome(val player: UUID, val pokemon: UUID, val species: String?, val action: Action)

    fun onLogin(player: UUID): List<Outcome> {
        val result = mutableListOf<Outcome>()
        for (entry in ledger.openFor(player).sortedByDescending { it.seq }) {
            try {
                if (entry.session == ledger.session) { ledger.close(entry.seq); continue }
                handle(entry)?.let { result += it; notify(it) }
            } catch (error: Exception) {
                LOG.error("[ZIAN-AUDIT] reconciliation of {} for player {} failed; the entry stays open", entry.pokemon, player, error)
            }
        }
        return result
    }

    private fun handle(e: ReconcileEntry): Outcome? {
        val later = ledger.later(e).filter { it.ticket != e.ticket }
        val inStore = pokemon.owns(e.player, e.pokemon)
        when (e.kind) {
            ReconcileKind.REMOVED -> {
                val duplicate = inStore && (offers.containsPokemon(e.pokemon) || later.any { it.player != e.player })
                if (!duplicate) { ledger.close(e.seq); return null }
                when (val r = pokemon.removeAnywhere(e.ticket, e.player, e.pokemon)) {
                    PokemonMutation.Applied -> {
                        LOG.warn("[ZIAN-AUDIT] duplicate Pokemon {} removed from player {} after a crash (ticket {})", e.pokemon, e.player, e.ticket)
                        ledger.close(e.seq)
                        return Outcome(e.player, e.pokemon, null, Action.DUPLICATE_REMOVED)
                    }
                    else -> { LOG.error("[ZIAN-AUDIT] could not remove duplicate {} from {}: {}", e.pokemon, e.player, r); return null }
                }
            }
            ReconcileKind.DELIVERED -> {
                val envelope = e.envelope
                if (inStore || envelope == null || offers.containsPokemon(e.pokemon) || later.isNotEmpty()) { ledger.close(e.seq); return null }
                val fresh = ledger.open(e.player, e.pokemon, e.ticket, ReconcileKind.DELIVERED, envelope)
                return when (val r = pokemon.deliver(e.ticket, e.player, envelope)) {
                    PokemonMutation.Applied -> {
                        ledger.close(e.seq)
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
