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
        assertEquals(store.serializeForTest(false), java.nio.file.Files.readString(dir.resolve("m.state")))
    }

    @Test fun duplicatePokemonInFileStillFailsClosed() {
        val path = dir.resolve("d.state")
        val one = DurableMarketStore(path).also { it.add(offer()) }.let { java.nio.file.Files.readAllLines(path)[1] }
        val other = one.replaceFirst(Regex("^O[|][^|]+"), "O|" + UUID.randomUUID())
        java.nio.file.Files.writeString(path, "ZIANGTS_V2|3\n$one\n$other\n")
        assertThrows(IllegalArgumentException::class.java) { DurableMarketStore(path) }
    }
}
