package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.ReconcileKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ReconciliationRetentionTest {
    @TempDir lateinit var dir: Path
    private val file get() = dir.resolve("reconciliation-v1.log")
    private fun openLines() = Files.readAllLines(file).count { it.contains("\"e\":\"open\"") }

    @Test fun openEntriesOfPlayersWhoNeverReturnAreClosedAfterNinetyDays() {
        var now = 1_000_000L
        val gone = UUID.randomUUID(); val recent = UUID.randomUUID()
        val first = DurableReconciliationLedger(file) { now }
        first.open(gone, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        now += 40L * 86_400_000
        first.open(recent, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        first.close()
        now += 51L * 86_400_000 /* 91 days since the first, 51 since the second */
        val later = DurableReconciliationLedger(file) { now }
        assertFalse(later.hasOpen(gone))
        assertTrue(later.hasOpen(recent))
        assertEquals(1, later.openCount())
        later.close()
    }

    @Test fun closedEntriesAreOnlyKeptWhileAnOlderOpenEntryOfTheSamePokemonNeedsThem() {
        val a = UUID.randomUUID(); val b = UUID.randomUUID(); val x = Kit.envelope(); val y = Kit.envelope()
        val first = DurableReconciliationLedger(file)
        /* X: open REMOVED (a) then closed DELIVERED (b): the closed one is evidence. Y: everything closed: useless. */
        first.open(a, x.pokemonId, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        val evidence = first.open(b, x.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, x)
        first.close(evidence)
        val s1 = first.open(a, y.pokemonId, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        val s2 = first.open(b, y.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, y)
        first.closeAll(listOf(s1, s2))
        first.close()
        val second = DurableReconciliationLedger(file)
        assertEquals(2, openLines(), "X's open entry and its newer closed one; nothing of Y")
        assertEquals(1, second.openCount())
        assertEquals(1, second.later(second.openFor(a).single()).size)
        second.close()
    }

    @Test fun entriesWrittenBeforeTheTimestampExistedAgeFromTheFirstLoad() {
        val a = UUID.randomUUID()
        Files.writeString(file, "{\"formatVersion\":1}\n{\"e\":\"open\",\"seq\":1,\"player\":\"$a\",\"pokemon\":\"${UUID.randomUUID()}\",\"ticket\":\"${UUID.randomUUID()}\",\"kind\":\"REMOVED\",\"session\":\"${UUID.randomUUID()}\"}\n")
        val ledger = DurableReconciliationLedger(file) { 5_000_000_000_000L }
        assertTrue(ledger.hasOpen(a), "unknown age: not closed on the first load")
        ledger.close()
        val later = DurableReconciliationLedger(file) { 5_000_000_000_000L + 91L * 86_400_000 }
        assertFalse(later.hasOpen(a))
        later.close()
    }

    @Test fun anAdminCanCloseOneEntryByHand() {
        val a = UUID.randomUUID()
        val ledger = DurableReconciliationLedger(file)
        val seq = ledger.open(a, UUID.randomUUID(), UUID.randomUUID(), ReconcileKind.REMOVED, null)
        assertEquals(listOf(seq), ledger.allOpen(10).map { it.seq })
        assertTrue(ledger.closeManual(seq))
        assertFalse(ledger.closeManual(seq))
        assertFalse(ledger.closeManual(9999))
        assertTrue(ledger.allOpen(10).isEmpty())
        ledger.close()
    }
}
