package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.*
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class TradeEngineUpdateLimitsTest {
    private fun setup(): Triple<TradeEngine, LoggingBook, Pair<UUID, PokemonEnvelope>> {
        val log = Log(); val book = LoggingBook(log); val seller = UUID.randomUUID(); val p = Kit.envelope()
        val pokemon = FakePokemon(log, mutableMapOf(p.pokemonId to p))
        return Triple(TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock), book, seller to p)
    }

    @Test fun newLimitsApplyToTheNextPublishAndOnlyNewOffersUseTheNewLifetime() {
        val (engine, book, sp) = setup(); val (seller, p) = sp
        engine.updateLimits(20, 20_000, 10, 100, Duration.ofHours(2))
        assertEquals(TradeResult.Rejected("price out of range"), engine.publish(seller, "S", p.pokemonId, Kit.payment))
        val ok = engine.publish(seller, "S", p.pokemonId, PaymentSpec(Kit.payment.adapter, Kit.payment.currency, 50))
        assertTrue(ok is TradeResult.Success)
        assertEquals(Kit.now.plus(Duration.ofHours(2)), (ok as TradeResult.Success).offer.expiresAt)
        engine.updateLimits(20, 1, 1, 100, Duration.ofHours(48))
        assertEquals(TradeResult.Rejected("market full"), engine.publish(seller, "S", UUID.randomUUID(), PaymentSpec(Kit.payment.adapter, Kit.payment.currency, 50)))
        assertEquals(1, book.size(), "lowering the cap deletes nothing")
    }

    @Test fun invalidLimitsAreRejectedAndChangeNothing() {
        val (engine, _, sp) = setup(); val (seller, p) = sp
        assertThrows(IllegalArgumentException::class.java) { engine.updateLimits(20, 20_000, 10, 5, Duration.ofHours(1)) }
        assertThrows(IllegalArgumentException::class.java) { engine.updateLimits(0, 20_000, 1, 5, Duration.ofHours(1)) }
        assertThrows(IllegalArgumentException::class.java) { engine.updateLimits(20, 20_000, 1, 5, Duration.ZERO) }
        assertTrue(engine.publish(seller, "S", p.pokemonId, Kit.payment) is TradeResult.Success, "defaults still in force")
    }
}
