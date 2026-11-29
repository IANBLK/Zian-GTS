package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.ReconcileKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class ReconciliationBoughtBackTest {
    @TempDir lateinit var dir: Path

    @Test fun aPokemonBoughtBackByTheSameSellerIsNotRemovedByTheirOldEntry() {
        val file = dir.resolve("reconciliation-v1.log")
        val a = UUID.randomUUID(); val b = UUID.randomUUID(); val x = Kit.envelope()
        /* A sells X, B buys it and lists it again, A buys it back, then the server crashes. */
        val crashed = DurableReconciliationLedger(file)
        crashed.open(a, x.pokemonId, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        crashed.open(b, x.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, x)
        crashed.open(b, x.pokemonId, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        crashed.open(a, x.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, x)
        crashed.close()
        val ledger = DurableReconciliationLedger(file)
        val log = Log()
        val storeOfA = FakePokemon(log, mutableMapOf(x.pokemonId to x))
        assertTrue(Reconciler(ledger, storeOfA, LoggingBook(log)).onLogin(a).isEmpty())
        assertTrue(storeOfA.owns(a, x.pokemonId), "X is legitimately A's again")
        assertEquals(0, storeOfA.deliveries)
        assertFalse(ledger.hasOpen(a))
        ledger.close()
    }

    @Test fun aRealDuplicateIsStillRemovedWhenTheLastMovementWentToSomeoneElse() {
        val file = dir.resolve("reconciliation-v1.log")
        val a = UUID.randomUUID(); val b = UUID.randomUUID(); val x = Kit.envelope()
        val crashed = DurableReconciliationLedger(file)
        crashed.open(a, x.pokemonId, UUID.randomUUID(), ReconcileKind.REMOVED, null)
        crashed.open(b, x.pokemonId, UUID.randomUUID(), ReconcileKind.DELIVERED, x)
        crashed.close()
        val ledger = DurableReconciliationLedger(file)
        val log = Log()
        val storeOfA = FakePokemon(log, mutableMapOf(x.pokemonId to x))
        assertEquals(1, Reconciler(ledger, storeOfA, LoggingBook(log)).onLogin(a).size)
        assertFalse(storeOfA.owns(a, x.pokemonId))
        ledger.close()
    }
}
