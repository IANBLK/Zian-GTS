package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.ReconcileKind
import com.zianblk.ziangts.v2.runtime.ZianGtsV2Runtime
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class ReconciliationWindowTest {
    @TempDir lateinit var dir: Path
    private val file get() = dir.resolve("reconciliation-v1.log")

    private fun run(elapsedMs: Long): Triple<Int, Int, Boolean> {
        var now = 1_000_000L
        val a = UUID.randomUUID(); val x = Kit.envelope()
        val ledger = DurableReconciliationLedger(file) { now }
        ledger.open(a, x.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, x)
        now += elapsedMs
        val swept = Reconciler(ledger, FakePokemon(Log()), LoggingBook(Log()), clock = { now }).sweepOld()
        ledger.close() /* crash; meanwhile the player released or traded X and Cobblemon saved that */
        val after = DurableReconciliationLedger(file) { now }
        val store = FakePokemon(Log())
        Reconciler(after, store, LoggingBook(Log())).onLogin(a)
        after.close()
        return Triple(swept, store.deliveries, store.owns(a, x.pokemonId))
    }

    @Test fun afterTheWindowACrashNeitherRedeliversNorRemovesAnything() {
        val (swept, deliveries, owns) = run(61_000)
        assertEquals(1, swept); assertEquals(0, deliveries); assertFalse(owns)
    }

    @Test fun insideTheWindowTheEntryStillProtectsAgainstALostDelivery() {
        val (swept, deliveries, owns) = run(30_000)
        assertEquals(0, swept); assertEquals(1, deliveries); assertTrue(owns)
    }

    @Test fun sweepOnlyLooksAtTheOldestEntriesInSmallBatches() {
        var now = 0L
        val ledger = DurableReconciliationLedger(file) { now }
        repeat(120) { ledger.open(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null); now += 1000 }
        now += 100_000
        val reconciler = Reconciler(ledger, FakePokemon(Log()), LoggingBook(Log()), clock = { now })
        assertEquals(50, reconciler.sweepOld(50))
        assertEquals(70, ledger.openCount())
        ledger.close()
    }

    @Test fun windowIsTwiceTheCobblemonSaveIntervalWithAMinimumOfSixtySeconds() {
        assertEquals(60_000L, ZianGtsV2Runtime.windowFor(null).let { if (it == 60_000L) it else -1 })
        assertEquals(60_000L, ZianGtsV2Runtime.windowFor(10))
        assertEquals(90_000L, ZianGtsV2Runtime.windowFor(45))
    }
}
