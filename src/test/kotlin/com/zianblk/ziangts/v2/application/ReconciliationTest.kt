package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.PokemonEnvelope
import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ReconciliationTest {
    @TempDir lateinit var dir: Path
    private val file get() = dir.resolve("reconciliation-v1.log")

    private fun engine(log: Log, book: LoggingBook, pokemon: FakePokemon, ledger: ReconciliationPort) =
        TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock, ledger = ledger)

    @Test fun crashAfterPublishRemovesTheDuplicateOnLoginAndOnlyOnce() {
        val log = Log(); val book = LoggingBook(log); val seller = UUID.randomUUID(); val p = Kit.envelope()
        val ledger1 = DurableReconciliationLedger(file)
        val pokemon1 = FakePokemon(log, mutableMapOf(p.pokemonId to p))
        assertTrue(engine(log, book, pokemon1, ledger1).publish(seller, "S", p.pokemonId, Kit.payment) is TradeResult.Success)
        ledger1.close() /* crash: no clean stop; Cobblemon had not saved, so the store still has the Pokemon */
        val ledger2 = DurableReconciliationLedger(file)
        val diskStore = FakePokemon(log, mutableMapOf(p.pokemonId to p))
        val outcomes = Reconciler(ledger2, diskStore, book).onLogin(seller)
        assertEquals(listOf(Reconciler.Action.DUPLICATE_REMOVED), outcomes.map { it.action })
        assertFalse(diskStore.owns(seller, p.pokemonId))
        assertTrue(Reconciler(ledger2, diskStore, book).onLogin(seller).isEmpty())
        assertEquals(0, ledger2.openFor(seller).size)
    }

    @Test fun crashAfterPurchaseRedeliversExactlyOnce() {
        val log = Log(); val book = LoggingBook(log); val buyer = UUID.randomUUID(); val seller = UUID.randomUUID()
        val offer = Kit.offer(seller); book.add(offer)
        val ledger1 = DurableReconciliationLedger(file)
        assertTrue(engine(log, book, FakePokemon(log), ledger1).purchase(buyer, offer.id) is TradeResult.Success)
        ledger1.close()
        val ledger2 = DurableReconciliationLedger(file)
        val diskStore = FakePokemon(log) /* the delivery was never saved */
        val reconciler = Reconciler(ledger2, diskStore, book)
        assertEquals(listOf(Reconciler.Action.REDELIVERED), reconciler.onLogin(buyer).map { it.action })
        assertEquals(1, diskStore.deliveries)
        assertTrue(diskStore.owns(buyer, offer.pokemon.pokemonId))
        assertTrue(reconciler.onLogin(buyer).isEmpty())
        assertEquals(1, diskStore.deliveries)
    }

    @Test fun crashDuringReconciliationNeverDuplicates() {
        val log = Log(); val book = LoggingBook(log); val buyer = UUID.randomUUID()
        val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val ledger1 = DurableReconciliationLedger(file)
        engine(log, book, FakePokemon(log), ledger1).purchase(buyer, offer.id)
        ledger1.close()
        /* Reconciliation delivers and Cobblemon saves, then the server dies before the old entry is closed. */
        val saved = FakePokemon(log)
        val inner = DurableReconciliationLedger(file)
        val failingClose = object : ReconciliationPort by inner {
            override fun close(seq: Long) = error("crash before closing")
        }
        Reconciler(failingClose, saved, book).onLogin(buyer)
        assertEquals(1, saved.deliveries)
        inner.close()
        val ledger3 = DurableReconciliationLedger(file)
        assertTrue(Reconciler(ledger3, saved, book).onLogin(buyer).isEmpty())
        assertEquals(1, saved.deliveries, "the Pokemon is in the saved store: nothing is delivered again")
        assertEquals(0, ledger3.openFor(buyer).size)
    }

    @Test fun nothingToFixLeavesTheStoreUntouched() {
        val log = Log(); val book = LoggingBook(log); val buyer = UUID.randomUUID()
        val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val ledger1 = DurableReconciliationLedger(file)
        val live = FakePokemon(log)
        engine(log, book, live, ledger1).purchase(buyer, offer.id)
        ledger1.close()
        val ledger2 = DurableReconciliationLedger(file) /* Cobblemon did save: the Pokemon is where it should be */
        val saved = FakePokemon(log, mutableMapOf(offer.pokemon.pokemonId to offer.pokemon))
        assertTrue(Reconciler(ledger2, saved, book).onLogin(buyer).isEmpty())
        assertEquals(0, saved.deliveries)
        assertTrue(saved.owns(buyer, offer.pokemon.pokemonId))
        assertEquals(0, ledger2.openFor(buyer).size)
    }

    @Test fun fullStorageKeepsTheRedeliveryPendingForTheNextLogin() {
        val log = Log(); val book = LoggingBook(log); val buyer = UUID.randomUUID(); val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val ledger1 = DurableReconciliationLedger(file)
        engine(log, book, FakePokemon(log), ledger1).purchase(buyer, offer.id); ledger1.close()
        val ledger2 = DurableReconciliationLedger(file)
        val full = object : PokemonPort by FakePokemon(log) {
            override fun deliver(operationId: UUID, playerId: UUID, pokemon: PokemonEnvelope) = PokemonMutation.Rejected("pokemon_storage_full")
        }
        assertEquals(listOf(Reconciler.Action.REDELIVERY_PENDING), Reconciler(ledger2, full, book).onLogin(buyer).map { it.action })
        val roomNow = FakePokemon(log)
        assertEquals(listOf(Reconciler.Action.REDELIVERED), Reconciler(ledger2, roomNow, book).onLogin(buyer).map { it.action })
    }

    @Test fun sameSessionEntriesJustCloseAndCleanStopDropsEverything() {
        val ledger = DurableReconciliationLedger(file); val player = UUID.randomUUID(); val pk = UUID.randomUUID()
        ledger.open(player, pk, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        val pokemon = FakePokemon(Log())
        assertTrue(Reconciler(ledger, pokemon, LoggingBook(Log())).onLogin(player).isEmpty())
        assertEquals(0, ledger.openCount())
        ledger.open(player, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        ledger.cleanStop(); ledger.close()
        assertEquals(0, DurableReconciliationLedger(file).openCount())
    }

    @Test fun ledgerFileIsTolerantAndFailsClosedOnFutureVersions() {
        val ledger = DurableReconciliationLedger(file); val player = UUID.randomUUID()
        ledger.open(player, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null); ledger.close()
        Files.writeString(file, Files.readString(file) + "{\"e\":\"open\",\"seq\":99,\"pla")
        assertEquals(1, DurableReconciliationLedger(file).openFor(player).size)
        val future = dir.resolve("future.log"); val text = "{\"formatVersion\":2}\n"
        Files.writeString(future, text)
        assertThrows(IllegalArgumentException::class.java) { DurableReconciliationLedger(future) }
        assertEquals(text, Files.readString(future))
    }
}
