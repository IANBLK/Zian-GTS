package com.zianblk.ziangts.v2.persistence

import com.zianblk.ziangts.v2.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

class DurableMarketStoreTest {
    @TempDir lateinit var dir: Path

    @Test fun offersAndProceedsSurviveReopen() {
        val path = dir.resolve("market-v2.state")
        val seller = UUID.randomUUID()
        val key = ProceedsKey("avecoins_wallet", "avecoins:coppercoin")
        val offer = TradeOffer(OfferId(UUID.randomUUID()), OfferOwner(seller, "Seller"),
            PaymentSpec(key.adapter, key.currency, 8),
            PokemonEnvelope(
                UUID.randomUUID(), "cobblemon:gimmighoul", 17, true, true,
                gender = "MALE", nature = "cobblemon:timid", ability = "cobblemon:levitate",
                ivs = listOf(31, 30, 29, 28, 27, 26),
                moves = listOf("cobblemon:tackle", "cobblemon:protect"),
                serialized = "{x:1}", legendary = true
            ),
            Instant.parse("2026-09-22T16:00:00Z"), Instant.parse("2026-09-24T16:00:00Z"))

        DurableMarketStore(path).apply { add(offer); credit(seller, key, 13); close() }
        val reopened = DurableMarketStore(path)

        assertEquals(offer, reopened.find(offer.id))
        assertEquals(13, reopened.balance(seller, key))
    }

    @Test fun legacyV1OfferStillLoadsWithSafeDefaults() {
        val path = dir.resolve("legacy-market-v1.state")
        val offerId = UUID.randomUUID()
        val seller = UUID.randomUUID()
        val pokemon = UUID.randomUUID()
        val sellerName = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("Seller".toByteArray())
        val payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("{legacy:1}".toByteArray())
        java.nio.file.Files.writeString(path, "ZIANGTS_V2|1\nO|$offerId|$seller|$sellerName|avecoins_wallet|avecoins:coppercoin|5|$pokemon|cobblemon:arceus|1|true|false|$payload|1780000000000|1880000000000\n")
        val loaded = DurableMarketStore(path).find(OfferId(offerId))!!
        assertEquals("{legacy:1}", loaded.pokemon.serialized)
        assertEquals("UNKNOWN", loaded.pokemon.gender)
        assertEquals(List(6) { 0 }, loaded.pokemon.ivs)
        assertTrue(loaded.pokemon.legendary)
    }

    @Test fun corruptHeaderFailsClosed() {
        val path = dir.resolve("market-v2.state")
        java.nio.file.Files.writeString(path, "NOT_ZIAN_GTS")
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(path) }
    }

    private fun offer(pokemon: UUID = UUID.randomUUID()) = TradeOffer(OfferId(UUID.randomUUID()), OfferOwner(UUID.randomUUID(), "S"),
        PaymentSpec("avecoins_wallet", "avecoins:coppercoin", 8),
        PokemonEnvelope(pokemon, "cobblemon:gimmighoul", 17, true, false, gender = "MALE", nature = "cobblemon:timid",
            ability = "cobblemon:levitate", ivs = listOf(1, 2, 3, 4, 5, 6), moves = listOf("a", "b"), serialized = "{x:1}", legendary = false),
        Instant.parse("2026-09-22T16:00:00Z"), Instant.parse("2026-09-24T16:00:00Z"))

    @Test fun cachedSerializationIsByteIdenticalAndTracksRemove() {
        val store = DurableMarketStore(dir.resolve("m.state"))
        val a = offer(); val b = offer()
        store.add(a); store.add(b)
        store.credit(UUID.randomUUID(), ProceedsKey("avecoins_wallet", "avecoins:coppercoin"), 5)
        assertEquals(store.serializeForTest(false), store.serializeForTest(true))
        assertEquals(store.serializeForTest(false), store.serializeForTest(true))
        store.remove(a.id)
        assertEquals(store.serializeForTest(false), store.serializeForTest(true))
        store.close()
        assertEquals(store.serializeForTest(false), java.nio.file.Files.readString(dir.resolve("m.state")))
    }

    @Test fun duplicatePokemonInFileStillFailsClosed() {
        val path = dir.resolve("d.state")
        val one = DurableMarketStore(path).also { it.add(offer()); it.close() }.let { java.nio.file.Files.readAllLines(path)[1] }
        val other = one.replaceFirst(Regex("^O[|][^|]+"), "O|" + UUID.randomUUID())
        java.nio.file.Files.writeString(path, "ZIANGTS_V2|3\n$one\n$other\n")
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(path) }
    }

    private val key = ProceedsKey("avecoins_wallet", "avecoins:coppercoin")
    private val seller = UUID.randomUUID()
    private fun journal() = dir.resolve("j.journal")
    private fun statePath() = dir.resolve("j.state")
    private fun lines(s: DurableMarketStore) = s.journalTextForTest().lines().filter { it.isNotEmpty() }
    private fun state(s: DurableMarketStore) = s.all().map { it.id } to s.balances(seller)
    private fun w(text: String) { java.nio.file.Files.deleteIfExists(statePath()); java.nio.file.Files.writeString(journal(), text) }
    private fun crcLine(head: String) = head + "|" + java.util.zip.CRC32().also { it.update(head.toByteArray()) }.value.toString(16) + "\n"
    private fun cLine(n: Long, amount: Long) = crcLine("C|$n|$seller|${key.adapter}|${key.currency}|$amount")

    @Test fun journalRoundTripAndClose() {
        val s = DurableMarketStore(statePath())
        assertEquals("ZIANGTS_V2|4|0\n", java.nio.file.Files.readString(statePath()))
        val a = offer(); val b = offer()
        s.add(a); s.add(b); s.credit(seller, key, 10); s.debit(seller, key, 4); s.remove(a.id)
        assertEquals(5, lines(s).size)
        val expected = state(s)
        s.abandonForTest()
        val r = DurableMarketStore(statePath())
        assertEquals(expected, state(r))
        assertEquals(0, java.nio.file.Files.size(journal()))
        r.close()
        assertTrue(java.nio.file.Files.readString(statePath()).startsWith("ZIANGTS_V2|4|5"))
        val r2 = DurableMarketStore(statePath())
        assertEquals(expected, state(r2))
        r2.close()
        assertThrows(IllegalStateException::class.java) { r2.credit(seller, key, 1) }
    }

    @Test fun truncatedOrBadLastLineIsDiscardedButMiddleLineFailsClosed() {
        fun bad(l: String) = l.dropLast(2) + (if (l[l.length - 2] == 'z') 'y' else 'z') + "\n"
        val good = cLine(1, 3) + cLine(2, 4)
        w(good + "C|3|" + seller + "|avecoins_wallet|avecoins:cop")
        DurableMarketStore(statePath()).also { assertEquals(7L, it.balance(seller, key)); assertEquals(0, java.nio.file.Files.size(journal())); it.close() }
        w(cLine(1, 3) + bad(cLine(2, 4)))
        DurableMarketStore(statePath()).also { assertEquals(3L, it.balance(seller, key)); it.close() }
        w(bad(cLine(1, 3)) + cLine(2, 4))
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
        w(cLine(1, 3) + "C|2|garbage\n" + cLine(3, 4))
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
        /* el fallo al cargar libera el bloqueo */
        w(cLine(1, 3)); DurableMarketStore(statePath()).close()
    }

    @Test fun crashBetweenSnapshotAndJournalClearDoesNotApplyTwice() {
        val s = DurableMarketStore(statePath())
        s.credit(seller, key, 3); s.credit(seller, key, 4)
        val old = s.journalTextForTest()
        s.close() /* snapshot con seq 2, diario vacio */
        java.nio.file.Files.writeString(journal(), old + cLine(3, 5)) /* lineas 1-2 ya incluidas, la 3 no */
        DurableMarketStore(statePath()).also { assertEquals(12L, it.balance(seller, key)); it.close() }
    }

    @Test fun sequenceGapsFailClosed() {
        w(cLine(1, 3) + cLine(3, 4))
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
        w(cLine(2, 3))
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
        w(cLine(2, 3) + cLine(1, 3))
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
    }

    @Test fun onlyOneStoreMayOwnTheJournal() {
        val s = DurableMarketStore(statePath())
        assertThrows(IllegalStateException::class.java) { DurableMarketStore(statePath()) }
        s.close()
        DurableMarketStore(statePath()).close()
    }

    @Test fun journalWriteFailureRollsBackAndBreaksIfTruncateFails() {
        val s = DurableMarketStore(statePath())
        s.credit(seller, key, 3)
        s.faultHook = { if (it == "write") throw java.io.IOException("disk") }
        assertThrows(java.io.IOException::class.java) { s.credit(seller, key, 4) }
        assertEquals(3L, s.balance(seller, key))
        s.faultHook = null
        s.credit(seller, key, 1)
        assertEquals(2, lines(s).size)
        s.faultHook = { throw java.io.IOException("disk") }
        assertThrows(java.io.IOException::class.java) { s.credit(seller, key, 4) }
        s.faultHook = null
        assertEquals(4L, s.balance(seller, key))
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
        s.abandonForTest()
        DurableMarketStore(statePath()).also { assertEquals(4L, it.balance(seller, key)); it.close() }
    }

    @Test fun failedForceBreaksTheStore() {
        val s = DurableMarketStore(statePath())
        s.faultHook = { if (it == "force") throw java.io.IOException("fsync") }
        assertThrows(java.io.IOException::class.java) { s.credit(seller, key, 4) }
        s.faultHook = null
        assertEquals(0L, s.balance(seller, key))
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
        s.close()
    }

    @Test fun v3StateMigratesToV4WithEmptyJournal() {
        val s = DurableMarketStore(statePath())
        s.add(offer()); s.credit(seller, key, 9); s.close()
        val v4 = java.nio.file.Files.readString(statePath())
        java.nio.file.Files.writeString(statePath(), v4.replaceFirst(Regex("^ZIANGTS_V2[|]4[|]\\d+"), "ZIANGTS_V2|3"))
        val loaded = DurableMarketStore(statePath())
        assertEquals(1, loaded.size()); assertEquals(9L, loaded.balance(seller, key))
        assertEquals(v4.replaceFirst(Regex("[|]\\d+\n"), "|0\n"), java.nio.file.Files.readString(statePath()))
        assertEquals(0, java.nio.file.Files.size(journal()))
        loaded.close()
    }

    @Test fun failedMigrationCheckpointFailsClosed() {
        java.nio.file.Files.writeString(statePath(), "ZIANGTS_V2|3\nP|$seller|${key.adapter}|${key.currency}|9\n")
        java.nio.file.Files.createDirectory(dir.resolve("j.state.tmp")) /* persist() no puede escribir */
        val s = DurableMarketStore(statePath())
        assertEquals(9L, s.balance(seller, key))
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
        s.close()
    }

    @Test fun readOnlyStoreNeverWrites() {
        java.nio.file.Files.writeString(statePath(), "ZIANGTS_V2|3\nP|$seller|${key.adapter}|${key.currency}|9\n")
        java.nio.file.Files.writeString(journal(), cLine(1, 2) + "C|2|cut")
        val r = DurableMarketStore(statePath(), true)
        assertEquals(11L, r.balance(seller, key))
        assertThrows(IllegalStateException::class.java) { r.credit(seller, key, 1) }
        r.close()
        assertTrue(java.nio.file.Files.readString(statePath()).startsWith("ZIANGTS_V2|3"))
        assertEquals(cLine(1, 2) + "C|2|cut", java.nio.file.Files.readString(journal()))
    }

    @Test fun checkpointAt256Lines() {
        val s = DurableMarketStore(statePath())
        repeat(255) { s.credit(seller, key, 1) }
        assertEquals(255, lines(s).size)
        s.credit(seller, key, 1)
        assertEquals(0, java.nio.file.Files.size(journal()))
        assertTrue(java.nio.file.Files.readString(statePath()).startsWith("ZIANGTS_V2|4|256"))
        s.credit(seller, key, 1)
        s.abandonForTest()
        DurableMarketStore(statePath()).also { assertEquals(257L, it.balance(seller, key)); it.close() }
    }

    @Test fun failedCheckpointDoesNotRetryOnEveryMutation() {
        val s = DurableMarketStore(statePath())
        java.nio.file.Files.createDirectory(dir.resolve("j.state.tmp"))
        repeat(256) { s.credit(seller, key, 1) } /* el punto de control falla, la operacion 256 sigue confirmada */
        repeat(3) { s.credit(seller, key, 1) }
        assertEquals(259, lines(s).size)
        s.abandonForTest()
        java.nio.file.Files.delete(dir.resolve("j.state.tmp"))
        DurableMarketStore(statePath()).also { assertEquals(259L, it.balance(seller, key)); it.close() }
    }

    @Test fun checkpointFailingAfterTruncateBreaksTheStoreWithoutLosingData() {
        val s = DurableMarketStore(statePath())
        repeat(255) { s.credit(seller, key, 1) }
        s.faultHook = { if (it == "checkpoint-force") throw java.io.IOException("fsync") }
        s.credit(seller, key, 1)
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
        s.abandonForTest()
        DurableMarketStore(statePath()).also { assertEquals(256L, it.balance(seller, key)); it.close() }
    }

    @Test fun removeAndCreditTimingWith2000Offers() {
        val s = DurableMarketStore(statePath())
        val ids = (1..2000).map { offer().also { o -> s.add(o) }.id }
        s.close()
        val j = DurableMarketStore(statePath())
        val t0 = System.nanoTime()
        ids.take(200).forEach { j.remove(it); j.credit(seller, key, 1) }
        println("journal: ${(System.nanoTime() - t0) / 200 / 1000} us per remove+credit")
        val t1 = System.nanoTime(); j.close()
        println("full snapshot (cost of each operation before): ${(System.nanoTime() - t1) / 1000} us -> ${(System.nanoTime() - t1) / 1000 * 2} us per remove+credit")
    }
}
