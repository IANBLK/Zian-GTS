package com.zianblk.ziangts.v2.runtime

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ZianGtsV2RuntimeLifecycleTest {
    @Test
    fun journalStillClosesWhenHistoryCloseFails() {
        var historyClosed = false
        var journalClosed = false
        val history = AutoCloseable {
            historyClosed = true
            throw IllegalStateException("history close failed")
        }
        val journal = AutoCloseable {
            journalClosed = true
        }

        val failure = ZianGtsV2Runtime.closeRuntimeResources(history, journal)

        assertTrue(historyClosed)
        assertTrue(journalClosed)
        assertNotNull(failure)
        assertEquals("history close failed", failure!!.message)
        assertEquals(0, failure.suppressed.size)
    }

    @Test
    fun bothCloseFailuresArePreservedWithoutSkippingJournal() {
        var journalClosed = false
        val history = AutoCloseable {
            throw IllegalStateException("history close failed")
        }
        val journal = AutoCloseable {
            journalClosed = true
            throw IllegalArgumentException("journal close failed")
        }

        val failure = ZianGtsV2Runtime.closeRuntimeResources(history, journal)

        assertTrue(journalClosed)
        assertNotNull(failure)
        assertEquals("history close failed", failure!!.message)
        assertEquals(1, failure.suppressed.size)
        assertEquals("journal close failed", failure.suppressed.single().message)
    }

    @Test
    fun successfulCloseReturnsNoFailure() {
        var historyClosed = false
        var journalClosed = false

        val failure = ZianGtsV2Runtime.closeRuntimeResources(
            AutoCloseable { historyClosed = true },
            AutoCloseable { journalClosed = true }
        )

        assertTrue(historyClosed)
        assertTrue(journalClosed)
        assertNull(failure)
    }
    @Test
    fun startupAllowedOnlyWhenNoRuntimeOwnerExists() {
        assertTrue(ZianGtsV2Runtime.mayStart(hasContext = false, hasBlockedJournal = false))
        assertFalse(ZianGtsV2Runtime.mayStart(hasContext = true, hasBlockedJournal = false))
        assertFalse(ZianGtsV2Runtime.mayStart(hasContext = false, hasBlockedJournal = true))
        assertFalse(ZianGtsV2Runtime.mayStart(hasContext = true, hasBlockedJournal = true))
    }


    @Test
    fun hotQuarantineOnlyClosesAnOpenMarketWithUnresolvedEvidence() {
        assertTrue(ZianGtsV2Runtime.shouldBlock(true, true))
        assertFalse(ZianGtsV2Runtime.shouldBlock(true, false))
        assertFalse(ZianGtsV2Runtime.shouldBlock(false, true), "an already blocked runtime is not blocked twice")
    }

    @org.junit.jupiter.api.io.TempDir lateinit var dir: java.nio.file.Path

    @Test
    fun blockedJournalPayloadIsCopiedToReadableRecoveryFiles() {
        val journal = com.zianblk.ziangts.v2.persistence.DurableTradeJournal(dir.resolve("transactions-v2.wal"))
        journal.use {
            val ticket = it.begin(com.zianblk.ziangts.v2.port.TradeOperation.PURCHASE, java.util.UUID.randomUUID())
            it.attach(ticket, "{\"pokemon\":\"nbt\"}")
            it.quarantine(ticket, "test")
            ZianGtsV2Runtime.dumpWalEvidence(dir.resolve("recovery"), it)
            ZianGtsV2Runtime.dumpWalEvidence(dir.resolve("recovery"), it)
            assertEquals("{\"pokemon\":\"nbt\"}", java.nio.file.Files.readString(dir.resolve("recovery/${ticket.operationId}.wal.json")))
        }
    }
}
