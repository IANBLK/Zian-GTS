package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class TradeEngineClaimCapacityTest {
    private val owner = UUID.randomUUID()
    private fun setup(balance: Long, capacity: Long): Triple<TradeEngine, FakeEconomy, LoggingProceeds> {
        val log = Log(); val economy = FakeEconomy(log, capacity); val proceeds = LoggingProceeds(log)
        proceeds.credit(owner, Kit.key, balance)
        return Triple(TradeEngine(LoggingBook(log), FakePokemon(log), economy, proceeds, ScriptJournal(log), Kit.clock), economy, proceeds)
    }

    @Test fun fullWalletPaysWhatFitsAndKeepsTheRestPending() {
        val (engine, economy, proceeds) = setup(100, 30)
        val result = engine.claim(owner, Kit.key)
        assertEquals(30L, (result as ClaimResult.Success).amount)
        assertEquals(listOf(30L), economy.deposits)
        assertEquals(70, proceeds.balance(owner, Kit.key))
    }

    @Test fun noRoomAtAllRejectsWithoutTouchingTheBalance() {
        val (engine, economy, proceeds) = setup(100, 0)
        assertEquals(ClaimResult.Rejected("wallet full"), engine.claim(owner, Kit.key))
        assertTrue(economy.deposits.isEmpty())
        assertEquals(100, proceeds.balance(owner, Kit.key))
    }

    @Test fun repeatedClaimsNeverPayMoreThanTheBalance() {
        val (engine, economy, proceeds) = setup(100, 60)
        engine.claim(owner, Kit.key)
        economy.capacity = Long.MAX_VALUE
        engine.claim(owner, Kit.key)
        assertTrue(engine.claim(owner, Kit.key) is ClaimResult.Rejected)
        assertEquals(100L, economy.deposits.sum())
        assertEquals(0, proceeds.balance(owner, Kit.key))
    }
}
