package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.v2.application.*
import com.zianblk.ziangts.v2.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class ExpiredSweepReconcilingTest {
    @Test fun eligibilityNeedsOnlineAndNotPendingReconciliation() {
        assertTrue(ZianGtsV2Runtime.eligibleForReturn(true, false))
        assertFalse(ZianGtsV2Runtime.eligibleForReturn(true, true))
        assertFalse(ZianGtsV2Runtime.eligibleForReturn(false, false))
    }

    @Test fun anExpiredOfferOfAPlayerBeingCheckedStaysUntilTheCheckEnds() {
        val log = Log(); val book = LoggingBook(log); val owner = UUID.randomUUID()
        val offer = TradeOffer(OfferId(UUID.randomUUID()), OfferOwner(owner, "S"), Kit.payment, Kit.envelope(), Kit.now.minusSeconds(7200), Kit.now.minusSeconds(3600))
        book.add(offer)
        val pokemon = FakePokemon(log)
        val engine = TradeEngine(book, pokemon, FakeEconomy(log), LoggingProceeds(log), ScriptJournal(log), Kit.clock)
        var reconciling = true
        assertTrue(engine.returnExpired({ ZianGtsV2Runtime.eligibleForReturn(true, reconciling) }, 3).isEmpty())
        assertEquals(0, pokemon.deliveries)
        reconciling = false
        assertEquals(1, engine.returnExpired({ ZianGtsV2Runtime.eligibleForReturn(true, reconciling) }, 3).size)
        assertEquals(1, pokemon.deliveries)
    }
}
