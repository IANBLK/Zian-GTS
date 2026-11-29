package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.*
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class TradeEngineEvidenceTest {
    private fun engine(log: Log, journal: TradeJournalPort, book: LoggingBook, pokemon: FakePokemon = FakePokemon(log),
                       economy: FakeEconomy = FakeEconomy(log), proceeds: ProceedsStore = LoggingProceeds(log)) =
        TradeEngine(book, pokemon, economy, proceeds, journal, Kit.clock, recovery = MemoryRecovery())

    @Test fun purchaseRecordsPokemonAndAmountBeforeOfferLeavesTheBook() {
        val log = Log(); val book = LoggingBook(log); val journal = ScriptJournal(log)
        val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        assertTrue(engine(log, journal, book).purchase(UUID.randomUUID(), offer.id) is TradeResult.Success)
        assertTrue(log.idx("attach") in 0 until log.idx("offers.remove"))
        val payload = journal.payloads.single()
        assertTrue(payload.contains("{nbt:1b}") && payload.contains("\"amount\": 8"))
    }

    @Test fun withdrawRecordsPokemonBeforeOfferLeavesTheBook() {
        val log = Log(); val book = LoggingBook(log); val journal = ScriptJournal(log)
        val seller = UUID.randomUUID(); val offer = Kit.offer(seller); book.add(offer)
        assertTrue(engine(log, journal, book).withdraw(seller, offer.id) is TradeResult.Success)
        assertTrue(log.idx("attach") in 0 until log.idx("offers.remove"))
    }

    @Test fun publishRecordsPokemonBeforeItLeavesTheParty() {
        val log = Log(); val seller = UUID.randomUUID(); val p = Kit.envelope()
        val pokemon = FakePokemon(log, mutableMapOf(p.pokemonId to p)); val journal = ScriptJournal(log)
        assertTrue(engine(log, journal, LoggingBook(log), pokemon).publish(seller, "S", p.pokemonId, Kit.payment) is TradeResult.Success)
        assertTrue(log.idx("attach") in 0 until log.idx("pokemon.remove"))
    }

    @Test fun failedEvidenceWriteTouchesNothingAndAbortsTheTicket() {
        val log = Log(); val book = LoggingBook(log); val journal = ScriptJournal(log, failAttach = true)
        val economy = FakeEconomy(log); val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val result = engine(log, journal, book, economy = economy).purchase(UUID.randomUUID(), offer.id)
        assertTrue(result is TradeResult.Rejected)
        assertNotNull(book.find(offer.id)); assertEquals(0, economy.withdraws)
        assertTrue(journal.quarantined.isEmpty(), "nothing was touched: abort, not quarantine")
        assertTrue(log.events.contains("abort"))
    }

    @Test fun replayingTheSameOperationNeverDuplicates() {
        val log = Log(); val book = LoggingBook(log); val journal = ScriptJournal(log)
        val pokemon = FakePokemon(log); val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val e = engine(log, journal, book, pokemon); val buyer = UUID.randomUUID()
        assertTrue(e.purchase(buyer, offer.id) is TradeResult.Success)
        assertTrue(e.purchase(buyer, offer.id) is TradeResult.Rejected)
        assertEquals(1, pokemon.deliveries)
    }

    @Test fun claimRecordsPhaseAndAmountBeforeDebit() {
        val log = Log(); val owner = UUID.randomUUID(); val proceeds = LoggingProceeds(log).also { it.credit(owner, Kit.key, 50) }
        val journal = ScriptJournal(log)
        val e = TradeEngine(LoggingBook(log), FakePokemon(log), FakeEconomy(log), proceeds, journal, Kit.clock)
        assertTrue(e.claim(owner, Kit.key) is ClaimResult.Success)
        assertTrue(log.idx("attach") in 0 until log.idx("debit:50"))
        assertTrue(journal.payloads.single().contains("BEFORE_PROCEEDS_DEBIT") && journal.payloads.single().contains("\"amount\": 50"))
    }

    @Test fun claimWithFailedEvidenceDoesNotDebit() {
        val log = Log(); val owner = UUID.randomUUID(); val proceeds = LoggingProceeds(log).also { it.credit(owner, Kit.key, 50) }
        val e = TradeEngine(LoggingBook(log), FakePokemon(log), FakeEconomy(log), proceeds, ScriptJournal(log, failAttach = true), Kit.clock)
        assertTrue(e.claim(owner, Kit.key) is ClaimResult.Rejected)
        assertEquals(50, proceeds.balance(owner, Kit.key))
        assertEquals(-1, log.idx("debit"))
    }
}
