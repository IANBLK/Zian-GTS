package com.zianblk.ziangts.v2.persistence

import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class DurableTradeJournalTest {
    @TempDir lateinit var dir: Path

    @Test fun malformedJournalDoesNotLeakItsFileLockOrRewriteEvidence() {
        val path = dir.resolve("broken.wal")
        val corrupt = byteArrayOf(1)
        java.nio.file.Files.write(path, corrupt)
        assertThrows(IllegalArgumentException::class.java) { DurableTradeJournal(path) }
        assertArrayEquals(corrupt, java.nio.file.Files.readAllBytes(path))
        // Simulate a separately verified operator repair, after the failed open has released its handle.
        java.nio.file.Files.write(path, byteArrayOf())
        DurableTradeJournal(path).use { assertFalse(it.blocksTrading()) }
    }

    @Test fun completedOperationDoesNotBlockAfterReopen() {
        val path = dir.resolve("transactions-v2.wal")
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            j.stage(t, TradeStage.BEFORE_PAYMENT)
            j.stage(t, TradeStage.PAYMENT_APPLIED)
            j.complete(t)
            assertFalse(j.blocksTrading())
        }
        DurableTradeJournal(path).use { assertFalse(it.blocksTrading()) }
    }

    @Test fun inTransitPayloadSurvivesRestartAndLegacyFramesStillReplay() {
        val path = dir.resolve("transactions-v2.wal")
        val id: UUID
        DurableTradeJournal(path).use { j ->
            val legacy = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            j.complete(legacy)
            val t = j.begin(TradeOperation.WITHDRAW, UUID.randomUUID())
            id = t.operationId
            j.attach(t, "{\"nbt\":\"x\"}")
            j.stage(t, TradeStage.BEFORE_POKEMON_DELIVERY)
        }
        DurableTradeJournal(path).use { j ->
            val pending = j.unresolved().single()
            assertEquals(id, pending.ticket.operationId)
            assertEquals("{\"nbt\":\"x\"}", pending.payload)
            assertEquals(TradeStage.BEFORE_POKEMON_DELIVERY, pending.stage)
        }
    }

    @Test fun brokenReferencesFileDoesNotBlockTheMarketOrGetOverwritten() {
        java.nio.file.Files.writeString(dir.resolve("references.json"), "{}")
        DurableTradeJournal(dir.resolve("transactions-v2.wal")).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID(), UUID.randomUUID(), "IAN")
            j.complete(t)
            assertFalse(j.blocksTrading())
            assertTrue(j.reference(t.operationId).startsWith("GTS-SIN-REF-"))
        }
        assertEquals("{}", java.nio.file.Files.readString(dir.resolve("references.json")))
    }

    @Test fun incompleteOperationSurvivesAndBlocks() {
        val path = dir.resolve("transactions-v2.wal")
        val id: UUID
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            id = t.operationId
            j.stage(t, TradeStage.PAYMENT_APPLIED)
        }
        DurableTradeJournal(path).use { j ->
            assertTrue(j.blocksTrading())
            assertEquals(id, j.unresolved().single().ticket.operationId)
            assertEquals(TradeStage.PAYMENT_APPLIED, j.unresolved().single().stage)
        }
    }

    @Test fun safeAbortClosesTicketAndSurvivesReopen() {
        val path = dir.resolve("transactions-v2.wal")
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            j.stage(t, TradeStage.BEFORE_PAYMENT)
            j.abort(t, "payment rejected and reservation restored")
            assertFalse(j.blocksTrading())
            assertTrue(j.unresolved().isEmpty())
        }
        DurableTradeJournal(path).use {
            assertFalse(it.blocksTrading())
            assertTrue(it.unresolved().isEmpty())
        }
    }

    @Test fun resolutionRequiresAuditNoteAndSurvivesReopen() {
        val path = dir.resolve("transactions-v2.wal")
        val id: UUID
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            id = t.operationId
            j.stage(t, TradeStage.PAYMENT_APPLIED)
            assertThrows(IllegalArgumentException::class.java) { j.resolve(id, "   ") }
            assertTrue(j.blocksTrading())
            j.resolve(id, "admin reconciled wallet and pokemon storage")
            assertFalse(j.blocksTrading())
        }
        DurableTradeJournal(path).use {
            assertFalse(it.blocksTrading())
            assertTrue(it.unresolved().isEmpty())
        }
    }

    @Test fun quarantineSurvivesReopenUntilExplicitResolve() {
        val path = dir.resolve("transactions-v2.wal")
        val id: UUID
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.CLAIM, UUID.randomUUID())
            id = t.operationId
            j.quarantine(t, "timeout")
        }
        DurableTradeJournal(path).use { j ->
            assertTrue(j.unresolved().single().quarantined)
            j.resolve(id, "admin verified external state")
            assertFalse(j.blocksTrading())
        }
        DurableTradeJournal(path).use { assertFalse(it.blocksTrading()) }
    }
    @Test fun runtimeCompleteCanBeReconciledDurablyAfterReopen() {
        val path = dir.resolve("transactions-v2.wal")
        val id: UUID
        DurableTradeJournal(path).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            id = t.operationId
            j.stage(t, TradeStage.PAYMENT_APPLIED)
            j.stage(t, TradeStage.POKEMON_DELIVERED)
            j.stage(t, TradeStage.PROCEEDS_CREDITED)
            j.stage(t, TradeStage.RUNTIME_COMPLETE)
        }

        DurableTradeJournal(path).use { j ->
            assertTrue(j.blocksTrading())
            assertEquals(id, j.unresolved().single().ticket.operationId)
            assertEquals(listOf(id), j.reconcileRuntimeComplete())
            assertFalse(j.blocksTrading())
        }

        DurableTradeJournal(path).use { j ->
            assertFalse(j.blocksTrading())
            assertTrue(j.unresolved().isEmpty())
        }
    }

    @Test fun reconciliationNeverClosesIncompleteOrQuarantinedTickets() {
        val incompletePath = dir.resolve("incomplete-v2.wal")
        DurableTradeJournal(incompletePath).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            j.stage(t, TradeStage.PAYMENT_APPLIED)
        }
        DurableTradeJournal(incompletePath).use { j ->
            assertTrue(j.reconcileRuntimeComplete().isEmpty())
            assertTrue(j.blocksTrading())
            assertEquals(TradeStage.PAYMENT_APPLIED, j.unresolved().single().stage)
        }

        val quarantinedPath = dir.resolve("quarantined-v2.wal")
        DurableTradeJournal(quarantinedPath).use { j ->
            val t = j.begin(TradeOperation.PURCHASE, UUID.randomUUID())
            j.stage(t, TradeStage.RUNTIME_COMPLETE)
            j.quarantine(t, "terminal journal state requires admin review")
        }
        DurableTradeJournal(quarantinedPath).use { j ->
            assertTrue(j.reconcileRuntimeComplete().isEmpty())
            assertTrue(j.blocksTrading())
            assertTrue(j.unresolved().single().quarantined)
        }
    }

    @Test fun openJournalKeepsExclusiveOwnershipUntilClosed() {
        val path = dir.resolve("exclusive-lock-v2.wal")
        val first = DurableTradeJournal(path)
        try {
            assertThrows(Exception::class.java) {
                DurableTradeJournal(path).use { }
            }
        } finally {
            first.close()
        }

        DurableTradeJournal(path).use {
            assertFalse(it.blocksTrading())
        }
    }

}
