package com.zianblk.ziangts.v2.application

import org.slf4j.LoggerFactory
import com.zianblk.ziangts.v2.domain.*
import com.zianblk.ziangts.v2.port.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

// Logger propio: la capa de aplicación no debe cargar la clase @Mod en pruebas.
private val LOG = LoggerFactory.getLogger("Zian GTS")
private val RETURN_RETRY = Duration.ofMinutes(10)

sealed interface ClaimResult {
    data class Success(val amount: Long, val key: ProceedsKey) : ClaimResult
    data class Rejected(val reason: String) : ClaimResult
    data class Quarantined(val operationId: UUID, val reason: String) : ClaimResult
}

sealed interface TradeResult {
    data class Success(val offer: TradeOffer) : TradeResult
    data class Rejected(val reason: String) : TradeResult
    data class Quarantined(val operationId: UUID, val reason: String) : TradeResult
}

class TradeEngine(
    private val offers: OfferBook,
    private val pokemon: PokemonPort,
    private val economy: EconomyPort,
    private val proceeds: ProceedsStore,
    private val journal: TradeJournalPort,
    private val clock: Clock,
    private val history: HistoryPort? = null,
    maxOffersPerPlayer: Int = 20,
    maxTotalOffers: Int = 20_000,
    minPrice: Long = 1,
    maxPrice: Long = Long.MAX_VALUE,
    offerLifetime: Duration = Duration.ofHours(48),
    private val faultHook: (TradeStage) -> Unit = {},
    private val mutationThreadCheck: () -> Boolean = { true },
    private val recovery: RecoveryPort? = null,
    private val ledger: ReconciliationPort? = null
) {
    /** Market limits, swapped as one unit so a publish never sees a half-applied change. */
    private data class Limits(val maxOffersPerPlayer: Int, val maxTotalOffers: Int, val minPrice: Long, val maxPrice: Long, val offerLifetime: Duration) {
        init {
            require(maxOffersPerPlayer > 0 && maxTotalOffers > 0)
            require(minPrice >= 1 && maxPrice >= minPrice)
            require(!offerLifetime.isZero && !offerLifetime.isNegative)
        }
    }

    @Volatile private var limits = Limits(maxOffersPerPlayer, maxTotalOffers, minPrice, maxPrice, offerLifetime)

    /** Validates like the constructor and changes nothing on failure. Published offers keep their expiry. */
    fun updateLimits(maxOffersPerPlayer: Int, maxTotalOffers: Int, minPrice: Long, maxPrice: Long, offerLifetime: Duration) {
        limits = Limits(maxOffersPerPlayer, maxTotalOffers, minPrice, maxPrice, offerLifetime)
    }

    private var mutating = false

    fun publish(
        sellerId: UUID,
        sellerName: String,
        pokemonId: UUID,
        payment: PaymentSpec
    ): TradeResult = mutate {
        val limits = limits
        if (payment.amount < limits.minPrice || payment.amount > limits.maxPrice)
            return@mutate TradeResult.Rejected("price out of range")
        if (offers.countOwnedBy(sellerId) >= limits.maxOffersPerPlayer)
            return@mutate TradeResult.Rejected("offer limit reached")
        if (offers.size() >= limits.maxTotalOffers)
            return@mutate TradeResult.Rejected("market full")
        if (offers.containsPokemon(pokemonId))
            return@mutate TradeResult.Rejected("pokemon already offered")

        val envelope = try {
            pokemon.inspectOwned(sellerId, pokemonId)
        } catch (error: Exception) {
            return@mutate TradeResult.Rejected("pokemon ownership check failed")
        } ?: return@mutate TradeResult.Rejected("pokemon is not owned by seller")

        val now = Instant.now(clock)
        val offer = TradeOffer(
            OfferId(UUID.randomUUID()),
            OfferOwner(sellerId, sellerName),
            payment,
            envelope,
            now,
            now.plus(limits.offerLifetime)
        )
        val ticket = try {
            journal.begin(TradeOperation.PUBLISH, pokemonId,sellerId,sellerName)
        } catch (error: Exception) {
            return@mutate TradeResult.Rejected("journal unavailable")
        }
        if (!attachEvidence(ticket, offer, null)) return@mutate TradeResult.Rejected("journal unavailable")
        try {
            journal.stage(ticket, TradeStage.BEFORE_POKEMON_REMOVE)
        } catch (error: Exception) {
            return@mutate TradeResult.Quarantined(ticket.operationId, "journal persistence failed before pokemon removal")
        }
        val removalEntry = try {
            ledger?.open(sellerId, pokemonId, ticket.operationId, ReconcileKind.REMOVED, null)
        } catch (error: Exception) {
            LOG.error("GTS ticket {} could not note the removal for crash reconciliation; nothing was changed", ticket.operationId, error)
            abortQuietly(ticket, "reconciliation entry failed before pokemon removal; nothing was changed: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Rejected("journal unavailable")
        }
        val removed = try {
            pokemon.removeOwned(ticket.operationId, sellerId, pokemonId)
        } catch (error: Exception) {
            journal.quarantine(ticket, "pokemon adapter threw during removal: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "pokemon removal outcome uncertain")
        }
        when (removed) {
            PokemonMutation.Applied -> stageAfterEffect(ticket, TradeStage.POKEMON_REMOVED)?.let {
                return@mutate dumpAndQuarantine(ticket, offer, null, TradeStage.POKEMON_REMOVED, it, "journal persistence failed after pokemon removal")
            }
            is PokemonMutation.Rejected -> {
                closeQuietly(removalEntry)
                // Rejected means the adapter knows removal did not happen.
                journal.abort(ticket, "pokemon removal rejected with no external side effect: ${removed.reason}")
                return@mutate TradeResult.Rejected(removed.reason)
            }
            is PokemonMutation.Uncertain -> {
                journal.quarantine(ticket, "pokemon removal uncertain: ${removed.reason}")
                return@mutate TradeResult.Quarantined(ticket.operationId, removed.reason)
            }
        }

        try {
            offers.add(offer)
        } catch (error: Exception) {
            journal.quarantine(ticket, "offer persistence failed after pokemon removal: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "offer persistence failed")
        }

        // The offer is already durable here. Journal failures must not be mislabeled as market persistence failures.
        try {
            journal.stage(ticket, TradeStage.RUNTIME_COMPLETE)
        } catch (error: Exception) {
            try {
                journal.quarantine(ticket, "journal runtime-complete stage failed after offer persistence: ${error.javaClass.simpleName}")
            } catch (quarantineError: Exception) {
                error.addSuppressed(quarantineError)
                throw error
            }
            return@mutate TradeResult.Quarantined(ticket.operationId, "journal persistence failed after offer creation")
        }

        try {
            journal.complete(ticket)
        } catch (error: Exception) {
            // Do not try to roll back the durable offer or disguise this as an OfferBook failure.
            throw error
        }
        TradeResult.Success(offer)
    }

    fun purchase(buyerId: UUID, offerId: OfferId): TradeResult = mutate {
        val historyReady = try { history?.available() ?: true } catch (error: Exception) { false }
        if (!historyReady) return@mutate TradeResult.Rejected("history unavailable")
        val offer = offers.find(offerId) ?: return@mutate TradeResult.Rejected("offer not found")
        val now = Instant.now(clock)
        if (!offer.purchasableBy(buyerId, now))
            return@mutate TradeResult.Rejected("offer is not purchasable")
        val canWithdraw = try {
            economy.canWithdraw(buyerId, offer.payment.currency, offer.payment.amount)
        } catch (error: Exception) {
            return@mutate TradeResult.Rejected("economy availability check failed")
        }
        if (!canWithdraw) return@mutate TradeResult.Rejected("insufficient funds")

        val ticket = try {
            journal.begin(TradeOperation.PURCHASE, offerId.value,buyerId,"JUGADOR")
        } catch (error: Exception) {
            return@mutate TradeResult.Rejected("journal unavailable")
        }
        if (!attachEvidence(ticket, offer, buyerId)) return@mutate TradeResult.Rejected("journal unavailable")

        // Reserve first so a reentrant/double purchase cannot observe the offer as available.
        val reserved = offers.remove(offerId)
        if (reserved == null) {
            journal.abort(ticket, "offer disappeared before reservation; no external side effect")
            return@mutate TradeResult.Rejected("offer disappeared")
        }

        try {
            journal.stage(ticket, TradeStage.BEFORE_PAYMENT)
        } catch (error: Exception) {
            // Nothing charged yet: put the offer back; dump to recovery only if that fails too.
            return@mutate restoreOrDump(ticket, reserved, buyerId, TradeStage.BEFORE_PAYMENT, error, "journal persistence failed before payment")
        }
        val charged = try {
            economy.withdraw(ticket.operationId, buyerId, reserved.payment.currency, reserved.payment.amount)
        } catch (error: Exception) {
            journal.quarantine(ticket, "payment adapter threw after reservation: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "payment outcome uncertain")
        }
        when (charged) {
            EconomyResult.Applied -> {
                try {
                    journal.stage(ticket, TradeStage.PAYMENT_APPLIED)
                } catch (error: Exception) {
                    return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.PAYMENT_APPLIED, error, "journal persistence failed after payment")
                }
                faultHook(TradeStage.PAYMENT_APPLIED)
            }
            is EconomyResult.Rejected -> {
                // Payment is known not to have happened, so restoring the reservation is safe.
                try {
                    offers.add(reserved)
                } catch (error: Exception) {
                    journal.quarantine(ticket, "payment rejected but offer restoration failed: ${error.javaClass.simpleName}")
                    return@mutate TradeResult.Quarantined(ticket.operationId, "offer restoration failed")
                }
                journal.abort(ticket, "payment rejected and offer reservation restored: ${charged.reason}")
                return@mutate TradeResult.Rejected(charged.reason)
            }
            is EconomyResult.Uncertain -> {
                journal.quarantine(ticket, "payment outcome uncertain: ${charged.reason}")
                return@mutate TradeResult.Quarantined(ticket.operationId, charged.reason)
            }
        }

        try {
            journal.stage(ticket, TradeStage.BEFORE_POKEMON_DELIVERY)
        } catch (error: Exception) {
            return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.BEFORE_POKEMON_DELIVERY, error, "journal persistence failed before pokemon delivery")
        }
        val deliveryEntry = try {
            ledger?.open(buyerId, reserved.pokemon.pokemonId, ticket.operationId, ReconcileKind.DELIVERED, reserved.pokemon)
        } catch (error: Exception) {
            return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.BEFORE_POKEMON_DELIVERY, error, "reconciliation entry failed before pokemon delivery")
        }
        val delivered = try {
            pokemon.deliver(ticket.operationId, buyerId, reserved.pokemon)
        } catch (error: Exception) {
            journal.quarantine(ticket, "pokemon adapter threw after payment: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "pokemon delivery outcome uncertain")
        }
        when (delivered) {
            PokemonMutation.Applied -> {
                stageAfterEffect(ticket, TradeStage.POKEMON_DELIVERED)?.let {
                    return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.POKEMON_DELIVERED, it, "journal persistence failed after pokemon delivery (already delivered; verify before restoring)")
                }
                faultHook(TradeStage.POKEMON_DELIVERED)
            }
            is PokemonMutation.Rejected -> {
                closeQuietly(deliveryEntry)
                // Delivery is known not to have happened. Compensate the already-applied payment,
                // then restore the reserved offer. Any uncertain/failed compensation must quarantine.
                val refunded = try {
                    economy.deposit(ticket.operationId, buyerId, reserved.payment.currency, reserved.payment.amount)
                } catch (error: Exception) {
                    journal.quarantine(ticket, "pokemon delivery rejected but refund adapter threw: ${error.javaClass.simpleName}")
                    return@mutate TradeResult.Quarantined(ticket.operationId, "buyer refund outcome uncertain")
                }
                when (refunded) {
                    EconomyResult.Applied -> Unit
                    is EconomyResult.Rejected -> {
                        journal.quarantine(ticket, "pokemon delivery rejected but buyer refund was rejected: ${refunded.reason}")
                        return@mutate TradeResult.Quarantined(ticket.operationId, "buyer refund rejected")
                    }
                    is EconomyResult.Uncertain -> {
                        journal.quarantine(ticket, "pokemon delivery rejected but buyer refund is uncertain: ${refunded.reason}")
                        return@mutate TradeResult.Quarantined(ticket.operationId, "buyer refund outcome uncertain")
                    }
                }
                try {
                    offers.add(reserved)
                } catch (error: Exception) {
                    journal.quarantine(ticket, "buyer refunded after delivery rejection but offer restoration failed: ${error.javaClass.simpleName}")
                    return@mutate TradeResult.Quarantined(ticket.operationId, "offer restoration failed after buyer refund")
                }
                journal.abort(ticket, "pokemon delivery rejected; buyer refunded and offer restored: ${delivered.reason}")
                return@mutate TradeResult.Rejected(delivered.reason)
            }
            is PokemonMutation.Uncertain -> {
                journal.quarantine(ticket, "pokemon delivery uncertain after payment: ${delivered.reason}")
                return@mutate TradeResult.Quarantined(ticket.operationId, delivered.reason)
            }
        }

        try {
            proceeds.credit(
                reserved.owner.playerId,
                ProceedsKey(reserved.payment.adapter, reserved.payment.currency),
                reserved.payment.amount
            )
        } catch (error: Exception) {
            journal.quarantine(ticket, "seller proceeds persistence failed after delivery: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "seller proceeds persistence failed")
        }

        stageAfterEffect(ticket, TradeStage.PROCEEDS_CREDITED)?.let {
            return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.PROCEEDS_CREDITED, it, "journal persistence failed after proceeds credit (pokemon already delivered)")
        }
        faultHook(TradeStage.PROCEEDS_CREDITED)

        try {
            history?.append(
                TradeHistoryRecord(
                    ticket.operationId,
                    reserved.id,
                    reserved.owner.playerId,
                    buyerId,
                    reserved.pokemon.pokemonId,
                    reserved.pokemon.species,
                    reserved.payment,
                    Instant.now(clock)
                )
            )
        } catch (error: Exception) {
            journal.quarantine(ticket, "history persistence failed after proceeds credit: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "history persistence failed")
        }

        stageAfterEffect(ticket, TradeStage.HISTORY_APPENDED)?.let {
            return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.HISTORY_APPENDED, it, "journal persistence failed after history append (trade already complete)")
        }
        faultHook(TradeStage.HISTORY_APPENDED)
        stageAfterEffect(ticket, TradeStage.RUNTIME_COMPLETE)?.let {
            return@mutate dumpAndQuarantine(ticket, reserved, buyerId, TradeStage.RUNTIME_COMPLETE, it, "journal persistence failed at runtime-complete (trade already complete)")
        }
        journal.complete(ticket)
        TradeResult.Success(reserved)
    }

    fun claim(ownerId: UUID, key: ProceedsKey): ClaimResult = mutateClaim {
        val amount = try {
            proceeds.balance(ownerId, key)
        } catch (error: Exception) {
            return@mutateClaim ClaimResult.Rejected("proceeds availability check failed")
        }
        if (amount <= 0) return@mutateClaim ClaimResult.Rejected("no proceeds available")
        val capacity = try {
            economy.depositCapacity(ownerId, key.currency)
        } catch (error: Exception) {
            return@mutateClaim ClaimResult.Rejected("economy availability check failed")
        }
        /* A full wallet takes what fits; the rest stays pending instead of blocking the whole claim. */
        val payable = minOf(amount, capacity)
        if (payable <= 0) return@mutateClaim ClaimResult.Rejected("wallet full")

        val ticket = try {
            journal.begin(TradeOperation.CLAIM, ownerId,ownerId,"JUGADOR")
        } catch (error: Exception) {
            return@mutateClaim ClaimResult.Rejected("journal unavailable")
        }
        /* Phase and amount are durable before the balance is touched, so a crash during debit leaves evidence. */
        try {
            journal.attach(ticket, claimEvidence(ticket, ownerId, key, payable))
        } catch (error: Exception) {
            LOG.error("GTS ticket {} could not persist the claim amount; nothing was changed", ticket.operationId, error)
            abortQuietly(ticket, "claim evidence could not be persisted; nothing was changed: ${error.javaClass.simpleName}")
            return@mutateClaim ClaimResult.Rejected("journal unavailable")
        }
        // Reserve internally first. A second/reentrant claim can no longer see this balance.
        try {
            proceeds.debit(ownerId, key, payable)
        } catch (error: Exception) {
            journal.quarantine(ticket, "proceeds reservation failed: ${error.javaClass.simpleName}")
            return@mutateClaim ClaimResult.Quarantined(ticket.operationId, "proceeds reservation failed")
        }
        stageAfterEffect(ticket, TradeStage.PROCEEDS_RESERVED)?.let { return@mutateClaim claimJournalFailure(ticket, ownerId, key, payable, it, TradeStage.PROCEEDS_RESERVED) }
        faultHook(TradeStage.PROCEEDS_RESERVED)
        stageAfterEffect(ticket, TradeStage.BEFORE_PAYMENT)?.let { return@mutateClaim claimJournalFailure(ticket, ownerId, key, payable, it, TradeStage.BEFORE_PAYMENT) }

        val deposited = try {
            economy.deposit(ticket.operationId, ownerId, key.currency, payable)
        } catch (error: Exception) {
            journal.quarantine(ticket, "claim payment adapter threw after proceeds reservation: ${error.javaClass.simpleName}")
            return@mutateClaim ClaimResult.Quarantined(ticket.operationId, "claim payment outcome uncertain")
        }
        return@mutateClaim when (deposited) {
            EconomyResult.Applied -> {
                stageAfterEffect(ticket, TradeStage.PAYMENT_APPLIED)?.let { return@mutateClaim claimJournalFailure(ticket, ownerId, key, payable, it, TradeStage.PAYMENT_APPLIED) }
                faultHook(TradeStage.PAYMENT_APPLIED)
                stageAfterEffect(ticket, TradeStage.RUNTIME_COMPLETE)?.let { return@mutateClaim claimJournalFailure(ticket, ownerId, key, payable, it, TradeStage.RUNTIME_COMPLETE) }
                journal.complete(ticket)
                ClaimResult.Success(payable, key)
            }
            is EconomyResult.Rejected -> {
                // Known non-application: restoring our reserved proceeds is safe.
                try {
                    proceeds.credit(ownerId, key, payable)
                } catch (error: Exception) {
                    journal.quarantine(ticket, "claim deposit rejected but proceeds restoration failed: ${error.javaClass.simpleName}")
                    return@mutateClaim ClaimResult.Quarantined(ticket.operationId, "proceeds restoration failed")
                }
                journal.abort(ticket, "claim deposit rejected and proceeds restored: ${deposited.reason}")
                ClaimResult.Rejected(deposited.reason)
            }
            is EconomyResult.Uncertain -> {
                // Never restore on uncertainty: doing so could allow a duplicate payout.
                journal.quarantine(ticket, "claim deposit outcome uncertain: ${deposited.reason}")
                ClaimResult.Quarantined(ticket.operationId, deposited.reason)
            }
        }
    }

    fun withdraw(ownerId: UUID, offerId: OfferId): TradeResult = mutate {
        val offer = offers.find(offerId) ?: return@mutate TradeResult.Rejected("offer not found")
        if (offer.owner.playerId != ownerId) return@mutate TradeResult.Rejected("offer is not owned by player")

        val ticket = try {
            journal.begin(TradeOperation.WITHDRAW, offerId.value,ownerId,"JUGADOR")
        } catch (error: Exception) {
            return@mutate TradeResult.Rejected("journal unavailable")
        }
        if (!attachEvidence(ticket, offer, null)) return@mutate TradeResult.Rejected("journal unavailable")
        val removed = offers.remove(offerId)
        if (removed == null) {
            journal.abort(ticket, "offer disappeared before withdrawal reservation; no external side effect")
            return@mutate TradeResult.Rejected("offer disappeared")
        }

        try {
            journal.stage(ticket, TradeStage.BEFORE_POKEMON_DELIVERY)
        } catch (error: Exception) {
            return@mutate restoreOrDump(ticket, removed, null, TradeStage.BEFORE_POKEMON_DELIVERY, error, "journal persistence failed before pokemon return")
        }
        val deliveryEntry = try {
            ledger?.open(ownerId, removed.pokemon.pokemonId, ticket.operationId, ReconcileKind.DELIVERED, removed.pokemon)
        } catch (error: Exception) {
            return@mutate restoreOrDump(ticket, removed, null, TradeStage.BEFORE_POKEMON_DELIVERY, error, "reconciliation entry failed before pokemon return")
        }
        val delivered = try {
            pokemon.deliver(ticket.operationId, ownerId, removed.pokemon)
        } catch (error: Exception) {
            journal.quarantine(ticket, "pokemon adapter threw during offer return: ${error.javaClass.simpleName}")
            return@mutate TradeResult.Quarantined(ticket.operationId, "pokemon return outcome uncertain")
        }
        when (delivered) {
            PokemonMutation.Applied -> {
                stageAfterEffect(ticket, TradeStage.POKEMON_DELIVERED)?.let {
                    return@mutate dumpAndQuarantine(ticket, removed, null, TradeStage.POKEMON_DELIVERED, it, "journal persistence failed after pokemon return (already delivered; verify before restoring)")
                }
                stageAfterEffect(ticket, TradeStage.RUNTIME_COMPLETE)?.let {
                    return@mutate dumpAndQuarantine(ticket, removed, null, TradeStage.RUNTIME_COMPLETE, it, "journal persistence failed at runtime-complete (pokemon already returned)")
                }
                journal.complete(ticket)
                TradeResult.Success(removed)
            }
            is PokemonMutation.Rejected -> {
                closeQuietly(deliveryEntry)
                // Delivery is known not to have happened, so restoring the offer is safe.
                try {
                    offers.add(removed)
                } catch (error: Exception) {
                    journal.quarantine(ticket, "pokemon return rejected but offer restoration failed: ${error.javaClass.simpleName}")
                    return@mutate TradeResult.Quarantined(ticket.operationId, "offer restoration failed")
                }
                journal.abort(ticket, "pokemon return rejected and offer reservation restored: ${delivered.reason}")
                TradeResult.Rejected(delivered.reason)
            }
            is PokemonMutation.Uncertain -> {
                journal.quarantine(ticket, "pokemon return uncertain: ${delivered.reason}")
                TradeResult.Quarantined(ticket.operationId, delivered.reason)
            }
        }
    }

    /** Serialized Pokemon and price go to the journal before the offer leaves the book; false means nothing was touched. */
    private fun attachEvidence(ticket: JournalTicket, offer: TradeOffer, buyerId: UUID?): Boolean = try {
        journal.attach(ticket, RecoveryRecord(ticket, TradeStage.PREPARED, offer, buyerId, offer.owner.playerId, Instant.now(clock), "in transit").toJson())
        true
    } catch (error: Exception) {
        LOG.error("GTS ticket {} could not persist in-transit evidence; nothing was changed", ticket.operationId, error)
        abortQuietly(ticket, "in-transit evidence could not be persisted; nothing was changed: ${error.javaClass.simpleName}")
        false
    }

    /** Journal write after an external effect: returns the failure instead of throwing so the caller can dump evidence. */
    /** Offers that failed to return (storage full...) are not retried for a while, so the journal does not fill with attempts. */
    private val returnRetryAfter = HashMap<OfferId, Instant>()

    /**
     * Gives expired offers back to their owners through the normal withdraw path (journal, evidence, delivery).
     * Offline owners are skipped and keep the offer pending until they connect. Server thread only.
     */
    fun returnExpired(isOnline: (UUID) -> Boolean, limit: Int): List<TradeOffer> {
        check(mutationThreadCheck()) { "TradeEngine mutation attempted outside the authorized server thread" }
        val now = Instant.now(clock)
        returnRetryAfter.values.removeIf { it.isBefore(now) }
        val returned = mutableListOf<TradeOffer>()
        var attempts = 0
        for (offer in offers.all()) {
            if (attempts >= limit) break
            if (offer.stateAt(now) == OfferState.CURRENT || offer.id in returnRetryAfter || !isOnline(offer.owner.playerId)) continue
            attempts++
            when (withdraw(offer.owner.playerId, offer.id)) {
                is TradeResult.Success -> returned += offer
                is TradeResult.Rejected -> returnRetryAfter[offer.id] = now.plus(RETURN_RETRY)
                is TradeResult.Quarantined -> break
            }
        }
        return returned
    }

    private fun closeQuietly(seq: Long?) {
        if (seq == null) return
        try { ledger?.close(seq) } catch (error: Exception) { LOG.error("GTS could not close reconciliation entry {}", seq, error) }
    }

    private fun stageAfterEffect(ticket: JournalTicket, stage: TradeStage): Exception? =
        try { journal.stage(ticket, stage); null } catch (error: Exception) { error }

    private fun claimJournalFailure(ticket: JournalTicket, ownerId: UUID, key: ProceedsKey, amount: Long, cause: Exception, stage: TradeStage): ClaimResult {
        LOG.error("GTS ticket {} stage {} journal failed during claim of {} {} for {}; evidence needs review",
            ticket.operationId, stage, amount, key.currency, ownerId, cause)
        quarantineQuietly(ticket, "claim journal persistence failed at $stage: ${cause.javaClass.simpleName}")
        return ClaimResult.Quarantined(ticket.operationId, "claim journal persistence failed")
    }

    private fun claimEvidence(ticket: JournalTicket, ownerId: UUID, key: ProceedsKey, amount: Long): String =
        com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(linkedMapOf(
            "formatVersion" to 1, "ticket" to ticket.operationId.toString(), "operation" to ticket.operation.name,
            "phase" to "BEFORE_PROCEEDS_DEBIT", "ownerId" to ownerId.toString(),
            "price" to mapOf("adapter" to key.adapter, "currency" to key.currency, "amount" to amount),
            "timestamp" to Instant.now(clock).toString()
        ))

    private fun restoreOrDump(
        ticket: JournalTicket, offer: TradeOffer, buyerId: UUID?, stage: TradeStage, cause: Exception, reason: String
    ): TradeResult {
        try {
            offers.add(offer)
        } catch (restoreError: Exception) {
            cause.addSuppressed(restoreError)
            return dumpAndQuarantine(ticket, offer, buyerId, stage, cause, "$reason; offer restoration failed")
        }
        LOG.error("GTS ticket {} stage {} journal failed; offer {} restored, nothing charged", ticket.operationId, stage, offer.id.value, cause)
        quarantineQuietly(ticket, "$reason: ${cause.javaClass.simpleName}")
        return TradeResult.Quarantined(ticket.operationId, reason)
    }

    private fun dumpAndQuarantine(
        ticket: JournalTicket, offer: TradeOffer, buyerId: UUID?, stage: TradeStage, cause: Exception, reason: String
    ): TradeResult {
        val record = RecoveryRecord(ticket, stage, offer, buyerId, offer.owner.playerId, Instant.now(clock), "$reason: ${cause.javaClass.simpleName}: ${cause.message}")
        LOG.error("GTS ticket {} stage {} journal failed; pokemon of offer {} needs recovery (buyer={}, seller={})",
            ticket.operationId, stage, offer.id.value, buyerId, offer.owner.playerId, cause)
        try {
            (recovery ?: throw IllegalStateException("no recovery store configured")).dump(record)
        } catch (dumpError: Exception) {
            // Last resort: the full data, including the serialized pokemon, goes to the log.
            LOG.error("GTS ticket {} recovery file FAILED, full data follows: {}", ticket.operationId, record.toJson(), dumpError)
        }
        quarantineQuietly(ticket, reason)
        return TradeResult.Quarantined(ticket.operationId, reason)
    }

    /** Nothing external happened yet: close the ticket as aborted instead of blocking the market with a quarantine. */
    private fun abortQuietly(ticket: JournalTicket, reason: String) {
        try { journal.abort(ticket, reason) } catch (error: Exception) {
            LOG.error("GTS ticket {} could not be aborted in the journal", ticket.operationId, error)
        }
    }

    private fun quarantineQuietly(ticket: JournalTicket, reason: String) {
        try { journal.quarantine(ticket, reason) } catch (error: Exception) {
            LOG.error("GTS ticket {} could not be quarantined in the journal", ticket.operationId, error)
        }
    }

    private fun mutateClaim(action: () -> ClaimResult): ClaimResult {
        check(mutationThreadCheck()) { "TradeEngine mutation attempted outside the authorized server thread" }
        if (mutating) return ClaimResult.Rejected("market mutation already in progress")
        mutating = true
        return try { action() } finally { mutating = false }
    }

    private fun mutate(action: () -> TradeResult): TradeResult {
        check(mutationThreadCheck()) { "TradeEngine mutation attempted outside the authorized server thread" }
        if (mutating) return TradeResult.Rejected("market mutation already in progress")
        mutating = true
        return try { action() } finally { mutating = false }
    }
}
