package com.zianblk.ziangts.v2.application

import com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger
import com.zianblk.ziangts.v2.port.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class PreEffectAbortTest {
    @TempDir lateinit var dir: Path

    @Test fun publishWithAFailingReconciliationNoteAbortsAndKeepsThePokemon() {
        val log = Log(); val seller = UUID.randomUUID(); val p = Kit.envelope()
        val pokemon = FakePokemon(log, mutableMapOf(p.pokemonId to p)); val journal = ScriptJournal(log)
        val real = DurableReconciliationLedger(dir.resolve("r.log"))
        val broken = object : ReconciliationPort by real {
            override fun open(player: UUID, pokemon: UUID, ticket: UUID, kind: ReconcileKind, envelope: com.zianblk.ziangts.v2.domain.PokemonEnvelope?): Long = error("disk full")
        }
        val engine = TradeEngine(LoggingBook(log), pokemon, FakeEconomy(log), LoggingProceeds(log), journal, Kit.clock, ledger = broken)
        assertEquals(TradeResult.Rejected("journal unavailable"), engine.publish(seller, "S", p.pokemonId, Kit.payment))
        assertTrue(pokemon.owns(seller, p.pokemonId))
        assertEquals(-1, log.idx("pokemon.remove"))
        assertTrue(journal.quarantined.isEmpty())
        assertTrue(log.events.contains("abort"))
        real.close()
    }

    @Test fun publishAndWithdrawWithAFailingEvidenceWriteAbort() {
        val log = Log(); val seller = UUID.randomUUID(); val p = Kit.envelope()
        val journal = ScriptJournal(log, failAttach = true)
        val pokemon = FakePokemon(log, mutableMapOf(p.pokemonId to p))
        val engine = TradeEngine(LoggingBook(log), pokemon, FakeEconomy(log), LoggingProceeds(log), journal, Kit.clock)
        assertTrue(engine.publish(seller, "S", p.pokemonId, Kit.payment) is TradeResult.Rejected)
        assertTrue(pokemon.owns(seller, p.pokemonId))
        assertTrue(journal.quarantined.isEmpty())
        assertEquals(1, log.events.count { it == "abort" })
    }

    @Test fun claimWithAFailingEvidenceWriteAbortsAndKeepsTheBalance() {
        val log = Log(); val owner = UUID.randomUUID(); val proceeds = LoggingProceeds(log).also { it.credit(owner, Kit.key, 50) }
        val journal = ScriptJournal(log, failAttach = true)
        val engine = TradeEngine(LoggingBook(log), FakePokemon(log), FakeEconomy(log), proceeds, journal, Kit.clock)
        assertTrue(engine.claim(owner, Kit.key) is ClaimResult.Rejected)
        assertEquals(50, proceeds.balance(owner, Kit.key))
        assertTrue(journal.quarantined.isEmpty())
        assertTrue(log.events.contains("abort"))
    }
}
