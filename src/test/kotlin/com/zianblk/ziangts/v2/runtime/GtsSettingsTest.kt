package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.v2.application.*
import com.zianblk.ziangts.v2.domain.PaymentSpec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class GtsSettingsTest {
    @TempDir lateinit var dir: Path

    @Test fun missingFileIsCreatedWithTheCurrentValues() {
        val file = dir.resolve("ziangts/market.json")
        assertEquals(GtsSettings(), GtsSettings.load(file))
        assertTrue(Files.readString(file).contains("\"formatVersion\": 1"))
        assertEquals(GtsSettings(maxOffersPerPlayer = 20, offerLifetimeHours = 48), GtsSettings.load(file))
    }

    @Test fun editedValuesAreReadAndMissingKeysKeepTheirDefaults() {
        val file = dir.resolve("m.json")
        Files.writeString(file, "{\"formatVersion\":1,\"maxOffersPerPlayer\":5,\"minPrice\":10,\"maxPrice\":500}")
        val s = GtsSettings.load(file)
        assertEquals(5, s.maxOffersPerPlayer); assertEquals(10, s.minPrice); assertEquals(500, s.maxPrice); assertEquals(48, s.offerLifetimeHours)
    }

    @Test fun futureVersionOrInvalidValuesFailClosedAndTheFileIsNotOverwritten() {
        val future = dir.resolve("f.json"); val text = "{\"formatVersion\":2,\"maxOffersPerPlayer\":3}"
        Files.writeString(future, text)
        assertThrows(IllegalArgumentException::class.java) { GtsSettings.load(future) }
        assertEquals(text, Files.readString(future))
        val bad = dir.resolve("b.json"); Files.writeString(bad, "{\"minPrice\":100,\"maxPrice\":5}")
        assertThrows(IllegalArgumentException::class.java) { GtsSettings.load(bad) }
        val garbage = dir.resolve("g.json"); Files.writeString(garbage, "no es json")
        assertThrows(Exception::class.java) { GtsSettings.load(garbage) }
        assertEquals("no es json", Files.readString(garbage))
    }

    @Test fun publishHonoursThePriceRangeAndPerPlayerLimit() {
        val log = Log(); val seller = UUID.randomUUID()
        val a = Kit.envelope(); val b = Kit.envelope()
        val pokemon = FakePokemon(log, mutableMapOf(a.pokemonId to a, b.pokemonId to b))
        val engine = TradeEngine(LoggingBook(log), pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock,
            maxOffersPerPlayer = 1, minPrice = 5, maxPrice = 100)
        fun price(n: Long) = PaymentSpec(Kit.payment.adapter, Kit.payment.currency, n)
        assertEquals(TradeResult.Rejected("price out of range"), engine.publish(seller, "S", a.pokemonId, price(4)))
        assertEquals(TradeResult.Rejected("price out of range"), engine.publish(seller, "S", a.pokemonId, price(101)))
        assertTrue(engine.publish(seller, "S", a.pokemonId, price(5)) is TradeResult.Success)
        assertEquals(TradeResult.Rejected("offer limit reached"), engine.publish(seller, "S", b.pokemonId, price(100)))
        assertTrue(pokemon.owns(seller, b.pokemonId))
    }
}
