package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.*
import com.zianblk.ziangts.v2.port.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Shared fakes for the risk-review tests: one ordered event log across journal, book, economy and pokemon. */
class Log { val events = mutableListOf<String>(); fun idx(prefix: String) = events.indexOfFirst { it.startsWith(prefix) } }

class ScriptJournal(
    val log: Log,
    var failStage: TradeStage? = null,
    var failAttach: Boolean = false,
    var failQuarantine: Boolean = false
) : TradeJournalPort {
    val payloads = mutableListOf<String>()
    val quarantined = mutableListOf<String>()
    override fun begin(operation: TradeOperation, subjectId: UUID): JournalTicket {
        log.events += "begin:$operation"; return JournalTicket(UUID.randomUUID(), operation)
    }
    override fun attach(ticket: JournalTicket, payload: String) {
        if (failAttach) error("attach failed")
        payloads += payload; log.events += "attach"
    }
    override fun stage(ticket: JournalTicket, stage: TradeStage) {
        if (stage == failStage) error("stage failed $stage")
        log.events += "stage:$stage"
    }
    override fun complete(ticket: JournalTicket) { log.events += "complete" }
    override fun abort(ticket: JournalTicket, reason: String) { log.events += "abort" }
    override fun quarantine(ticket: JournalTicket, reason: String) {
        if (failQuarantine) error("quarantine failed")
        quarantined += reason; log.events += "quarantine"
    }
}

class LoggingBook(val log: Log, val inner: InMemoryOfferBook = InMemoryOfferBook()) : OfferBook by inner {
    override fun remove(id: OfferId): TradeOffer? { log.events += "offers.remove"; return inner.remove(id) }
}

class LoggingProceeds(val log: Log, val inner: InMemoryProceedsStore = InMemoryProceedsStore()) : ProceedsStore by inner {
    override fun debit(owner: UUID, key: ProceedsKey, amount: Long) { log.events += "debit:$amount"; inner.debit(owner, key, amount) }
}

class FakeEconomy(val log: Log, var capacity: Long = Long.MAX_VALUE) : EconomyPort {
    val deposits = mutableListOf<Long>()
    var withdraws = 0
    override fun canWithdraw(playerId: UUID, currency: String, amount: Long) = true
    override fun withdraw(operationId: UUID, playerId: UUID, currency: String, amount: Long): EconomyResult {
        withdraws++; log.events += "withdraw"; return EconomyResult.Applied
    }
    override fun deposit(operationId: UUID, playerId: UUID, currency: String, amount: Long): EconomyResult {
        deposits += amount; log.events += "deposit:$amount"; return EconomyResult.Applied
    }
    override fun depositCapacity(playerId: UUID, currency: String): Long = capacity
}

class FakePokemon(val log: Log, val owned: MutableMap<UUID, PokemonEnvelope> = mutableMapOf()) : PokemonPort {
    var deliveries = 0
    override fun inspectOwned(playerId: UUID, pokemonId: UUID) = owned[pokemonId]
    override fun removeOwned(operationId: UUID, playerId: UUID, pokemonId: UUID): PokemonMutation {
        log.events += "pokemon.remove"; owned.remove(pokemonId); return PokemonMutation.Applied
    }
    override fun deliver(operationId: UUID, playerId: UUID, pokemon: PokemonEnvelope): PokemonMutation {
        deliveries++; log.events += "pokemon.deliver"; owned[pokemon.pokemonId] = pokemon; return PokemonMutation.Applied
    }
    override fun owns(playerId: UUID, pokemonId: UUID) = pokemonId in owned
    override fun removeAnywhere(operationId: UUID, playerId: UUID, pokemonId: UUID): PokemonMutation =
        if (owned.remove(pokemonId) != null) PokemonMutation.Applied else PokemonMutation.Rejected("pokemon_not_found")
}

class MemoryRecovery : RecoveryPort {
    val dumps = mutableListOf<RecoveryRecord>()
    override fun dump(record: RecoveryRecord) { dumps += record }
}

object Kit {
    val now: Instant = Instant.parse("2026-09-22T16:00:00Z")
    val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    val payment = PaymentSpec("avecoins_wallet", "avecoins:coppercoin", 8)
    val key = ProceedsKey(payment.adapter, payment.currency)
    fun envelope() = PokemonEnvelope(UUID.randomUUID(), "cobblemon:gimmighoul", 17, false, false, "{nbt:1b}")
    fun offer(seller: UUID, p: PokemonEnvelope = envelope(), amount: Long = 8) =
        TradeOffer(OfferId(UUID.randomUUID()), OfferOwner(seller, "Seller"), PaymentSpec(payment.adapter, payment.currency, amount), p, now, now.plusSeconds(3600))
}
