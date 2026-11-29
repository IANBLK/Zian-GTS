package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

/** A journal that dies right after each external effect: dump + quarantine, never a thrown exception, never a duplicate. */
class TradeEngineStageFailureTest {
    private fun purchaseWith(failAt: TradeStage): Triple<TradeResult, MemoryRecovery, FakePokemon> {
        val log = Log(); val book = LoggingBook(log); val recovery = MemoryRecovery(); val pokemon = FakePokemon(log)
        val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val engine = TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log, failStage = failAt), Kit.clock, recovery = recovery)
        return Triple(engine.purchase(UUID.randomUUID(), offer.id), recovery, pokemon)
    }

    @Test fun everyPurchaseStageAfterAnEffectDumpsAndQuarantines() {
        for (stage in listOf(TradeStage.POKEMON_DELIVERED, TradeStage.PROCEEDS_CREDITED, TradeStage.HISTORY_APPENDED, TradeStage.RUNTIME_COMPLETE)) {
            val (result, recovery, pokemon) = purchaseWith(stage)
            assertTrue(result is TradeResult.Quarantined, "$stage")
            assertEquals(1, recovery.dumps.size, "$stage")
            assertEquals(1, pokemon.deliveries, "$stage: delivered exactly once")
            assertTrue(recovery.dumps.single().toJson().contains("\"paymentApplied\": true"), "$stage")
        }
    }

    @Test fun withdrawStageFailureAfterDeliveryDumpsAndQuarantines() {
        for (stage in listOf(TradeStage.POKEMON_DELIVERED, TradeStage.RUNTIME_COMPLETE)) {
            val log = Log(); val book = LoggingBook(log); val recovery = MemoryRecovery(); val pokemon = FakePokemon(log)
            val seller = UUID.randomUUID(); val offer = Kit.offer(seller); book.add(offer)
            val engine = TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log, failStage = stage), Kit.clock, recovery = recovery)
            assertTrue(engine.withdraw(seller, offer.id) is TradeResult.Quarantined, "$stage")
            assertEquals(1, recovery.dumps.size, "$stage")
            assertEquals(1, pokemon.deliveries, "$stage")
            assertTrue(engine.withdraw(seller, offer.id) is TradeResult.Rejected, "$stage: a retry finds nothing to return")
        }
    }

    @Test fun claimStageFailureQuarantinesAndNeverPaysTwice() {
        for (stage in listOf(TradeStage.PROCEEDS_RESERVED, TradeStage.BEFORE_PAYMENT, TradeStage.PAYMENT_APPLIED, TradeStage.RUNTIME_COMPLETE)) {
            val log = Log(); val owner = UUID.randomUUID(); val economy = FakeEconomy(log)
            val proceeds = LoggingProceeds(log).also { it.credit(owner, Kit.key, 40) }
            val journal = ScriptJournal(log, failStage = stage)
            val engine = TradeEngine(LoggingBook(log), FakePokemon(log), economy, proceeds, journal, Kit.clock)
            assertTrue(engine.claim(owner, Kit.key) is ClaimResult.Quarantined, "$stage")
            assertEquals(1, journal.quarantined.size, "$stage")
            assertTrue(economy.deposits.size <= 1 && economy.deposits.sum() <= 40, "$stage")
            assertEquals(0, proceeds.balance(owner, Kit.key), "$stage: reserved balance is not restored on ambiguity")
        }
    }
}
