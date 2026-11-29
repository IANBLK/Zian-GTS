package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.ReconcileKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class CleanStopTimingTest {
    @TempDir lateinit var dir: Path

    @Test fun theLedgerIsOnlyMarkedStoppedWhenTheServerStoppedHandlerRuns() {
        val file = dir.resolve("reconciliation-v1.log")
        val player = UUID.randomUUID()
        val ledger = DurableReconciliationLedger(file)
        ledger.open(player, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        /* ServerStoppingEvent: ZianGtsV2Runtime.stop() no longer touches the ledger, so a crash here keeps the entry. */
        ledger.close()
        assertTrue(DurableReconciliationLedger(file).also { it.close() }.hasOpen(player))
        /* ServerStoppedEvent: Cobblemon has saved; now the marker of THIS session is written. */
        val other = UUID.randomUUID()
        val second = DurableReconciliationLedger(file)
        second.open(other, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        assertNull(ZianGtsV2Runtime.closeLedgerCleanly(second))
        val third = DurableReconciliationLedger(file)
        assertFalse(third.hasOpen(other), "cleanly stopped session: dropped")
        assertTrue(third.hasOpen(player), "the crashed session before it is untouched")
        third.close()
    }
}
