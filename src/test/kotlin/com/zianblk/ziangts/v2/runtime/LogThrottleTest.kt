package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.v2.application.*
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class LogThrottleTest {
    @Test fun oneLinePerKeyPerIntervalAndBoundedKeys() {
        val t = LogThrottle(1000, 2)
        assertTrue(t.allow("a", 0)); assertFalse(t.allow("a", 999)); assertTrue(t.allow("a", 1000))
        assertTrue(t.allow("b", 1000)); assertFalse(t.allow("c", 1001), "table is full: the extra key is dropped, not stored")
    }

    @Test fun walletFailureIsReportedAsFailureNotAsInsufficientFunds() {
        val log = Log(); val book = LoggingBook(log); val offer = Kit.offer(UUID.randomUUID()); book.add(offer)
        val broken = object : EconomyPort {
            override fun canWithdraw(playerId: UUID, currency: String, amount: Long): Boolean = error("wallet unreadable")
            override fun withdraw(operationId: UUID, playerId: UUID, currency: String, amount: Long) = EconomyResult.Applied
            override fun deposit(operationId: UUID, playerId: UUID, currency: String, amount: Long) = EconomyResult.Applied
        }
        val engine = TradeEngine(book, FakePokemon(log), broken, LoggingProceeds(log), ScriptJournal(log), Kit.clock)
        assertEquals(TradeResult.Rejected("economy availability check failed"), engine.purchase(UUID.randomUUID(), offer.id))
        assertNotNull(book.find(offer.id))
    }
}
