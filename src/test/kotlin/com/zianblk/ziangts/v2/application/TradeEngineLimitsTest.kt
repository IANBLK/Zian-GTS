package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.domain.*
import com.zianblk.ziangts.v2.network.PageRateLimiter
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class TradeEngineLimitsTest {
    private fun expired(seller: UUID): TradeOffer =
        TradeOffer(OfferId(UUID.randomUUID()), OfferOwner(seller, "S"), Kit.payment, Kit.envelope(), Kit.now.minusSeconds(7200), Kit.now.minusSeconds(3600))

    @Test fun globalCapRejectsNewOffersButNotWithdrawals() {
        val log = Log(); val book = LoggingBook(log); val seller = UUID.randomUUID()
        val existing = Kit.offer(UUID.randomUUID()); book.add(existing)
        val p = Kit.envelope(); val pokemon = FakePokemon(log, mutableMapOf(p.pokemonId to p))
        val engine = TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock, maxTotalOffers = 1)
        assertEquals(TradeResult.Rejected("market full"), engine.publish(seller, "S", p.pokemonId, Kit.payment))
        assertTrue(pokemon.owns(seller, p.pokemonId), "the pokemon stays with its owner")
        assertTrue(engine.withdraw(existing.owner.playerId, existing.id) is TradeResult.Success)
    }

    @Test fun expiredOffersReturnToOnlineOwnersOnceAndOfflineOnesStayPending() {
        val log = Log(); val book = LoggingBook(log); val online = UUID.randomUUID(); val offline = UUID.randomUUID()
        val a = expired(online); val b = expired(offline); val live = Kit.offer(online)
        listOf(a, b, live).forEach { book.add(it) }
        val pokemon = FakePokemon(log)
        val engine = TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock)
        assertEquals(listOf(a), engine.returnExpired({ it == online }, 5))
        assertEquals(emptyList<TradeOffer>(), engine.returnExpired({ it == online }, 5), "idempotent: nothing returns twice")
        assertEquals(1, pokemon.deliveries)
        assertNotNull(book.find(b.id)); assertNotNull(book.find(live.id))
        assertEquals(listOf(b), engine.returnExpired({ true }, 5), "pending for when the owner connects")
        assertEquals(2, pokemon.deliveries)
    }

    @Test fun failedReturnIsNotRetriedEverySweep() {
        val log = Log(); val book = LoggingBook(log); val owner = UUID.randomUUID(); val o = expired(owner); book.add(o)
        val full = object : PokemonPort {
            var tries = 0
            override fun inspectOwned(playerId: UUID, pokemonId: UUID): PokemonEnvelope? = null
            override fun removeOwned(operationId: UUID, playerId: UUID, pokemonId: UUID) = PokemonMutation.Applied
            override fun deliver(operationId: UUID, playerId: UUID, pokemon: PokemonEnvelope): PokemonMutation { tries++; return PokemonMutation.Rejected("pokemon_storage_full") }
            override fun owns(playerId: UUID, pokemonId: UUID) = false
        }
        val engine = TradeEngine(book, full, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock)
        engine.returnExpired({ true }, 5); engine.returnExpired({ true }, 5)
        assertEquals(1, full.tries)
        assertNotNull(book.find(o.id), "the offer stays for a later attempt")
    }

    @Test fun pageRequestsAreLimitedPerPlayer() {
        val limiter = PageRateLimiter(5); val a = UUID.randomUUID(); val b = UUID.randomUUID()
        assertTrue(limiter.allow(a, 100)); assertFalse(limiter.allow(a, 103)); assertTrue(limiter.allow(b, 103))
        assertTrue(limiter.allow(a, 105))
    }
}
