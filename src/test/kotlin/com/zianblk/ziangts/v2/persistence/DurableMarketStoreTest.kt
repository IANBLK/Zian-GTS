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

        DurableMarketStore(path).apply { add(offer); credit(seller, key, 13) }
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
    private fun journal() = dir.resolve("j.journal")
    private fun statePath() = dir.resolve("j.state")
    private fun lines() = java.nio.file.Files.readAllLines(journal())

    private fun state(s: DurableMarketStore) = s.all().map { it.id } to s.balances(seller)
    private val seller = UUID.randomUUID()

    @Test fun journalRoundTripAndClose() {
        val s = DurableMarketStore(statePath())
        val a = offer(); val b = offer()
        s.add(a); s.add(b); s.credit(seller, key, 10); s.debit(seller, key, 4); s.remove(a.id)
        assertEquals(5, lines().size)
        assertFalse(java.nio.file.Files.exists(statePath()))
        val expected = state(s)
        assertEquals(expected, state(DurableMarketStore(statePath())))
        assertEquals(0, java.nio.file.Files.size(journal()))
        s.close()
        assertTrue(java.nio.file.Files.readString(statePath()).startsWith("ZIANGTS_V2|4|"))
        assertEquals(0, java.nio.file.Files.size(journal()))
        assertEquals(expected, state(DurableMarketStore(statePath())))
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
    }

    private fun crcLine(head: String) = head + "|" + java.util.zip.CRC32().also { it.update(head.toByteArray()) }.value.toString(16) + "\n"

    @Test fun truncatedOrBadLastLineIsDiscardedButMiddleLineFailsClosed() {
        val s = DurableMarketStore(statePath())
        s.credit(seller, key, 3); s.credit(seller, key, 4)
        val good = lines()
        fun w(text: String) { java.nio.file.Files.deleteIfExists(statePath()); java.nio.file.Files.writeString(journal(), text) }
        fun bad(l: String) = l.dropLast(1) + (if (l.last() == 'z') 'y' else 'z')
        w(good.joinToString("") { it + "\n" } + "C|3|" + seller + "|avecoins_wallet|avecoins:cop")
        assertEquals(7L, DurableMarketStore(statePath()).balance(seller, key))
        assertEquals(0, java.nio.file.Files.size(journal()))
        w(good[0] + "\n" + bad(good[1]) + "\n")
        assertEquals(3L, DurableMarketStore(statePath()).balance(seller, key))
        w(bad(good[0]) + "\n" + good[1] + "\n")
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(statePath()) }
    }

    @Test fun crashBetweenSnapshotAndJournalClearDoesNotApplyTwice() {
        val s = DurableMarketStore(statePath())
        s.credit(seller, key, 3); s.credit(seller, key, 4)
        val old = java.nio.file.Files.readString(journal())
        s.close() /* snapshot con seq 2, diario vacio */
        val third = crcLine("C|3|$seller|${key.adapter}|${key.currency}|5")
        java.nio.file.Files.writeString(journal(), old + third) /* lineas 1-2 ya incluidas, la 3 no */
        assertEquals(12L, DurableMarketStore(statePath()).balance(seller, key))
    }

    @Test fun journalWriteFailureRollsBackAndBreaksIfTruncateFails() {
        val s = DurableMarketStore(statePath())
        s.credit(seller, key, 3)
        s.faultHook = { if (it == "write") throw java.io.IOException("disk") }
        assertThrows(java.io.IOException::class.java) { s.credit(seller, key, 4) }
        assertEquals(3L, s.balance(seller, key))
        s.faultHook = null
        s.credit(seller, key, 1)
        assertEquals(4L, DurableMarketStore(statePath()).balance(seller, key))
        s.faultHook = { throw java.io.IOException("disk") }
        assertThrows(java.io.IOException::class.java) { s.credit(seller, key, 4) }
        s.faultHook = null
        assertEquals(4L, s.balance(seller, key))
        assertThrows(IllegalStateException::class.java) { s.credit(seller, key, 1) }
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
    }

    @Test fun checkpointAt256Lines() {
        val s = DurableMarketStore(statePath())
        repeat(255) { s.credit(seller, key, 1) }
        assertEquals(255, lines().size)
        assertFalse(java.nio.file.Files.exists(statePath()))
        s.credit(seller, key, 1)
        assertEquals(0, java.nio.file.Files.size(journal()))
        assertTrue(java.nio.file.Files.readString(statePath()).startsWith("ZIANGTS_V2|4|256"))
        s.credit(seller, key, 1)
        assertEquals(257L, DurableMarketStore(statePath()).balance(seller, key))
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
