package com.zianblk.ziangts.v2.runtime

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class MarketEditorChecksTest {
    @TempDir lateinit var dir: Path
    private val ok = MarketEditorChecks.check(20, 48, 1, Long.MAX_VALUE, 20_000)

    @Test fun validValuesAndBoundariesPass() {
        assertTrue(ok.isEmpty())
        assertTrue(MarketEditorChecks.check(1, 1, 1, 1, 1).isEmpty())
        assertTrue(MarketEditorChecks.check(1000, 8760, 5, 5, 1_000_000).isEmpty())
        assertEquals(GtsSettings(5, 10, 2, 9, 7), MarketEditorChecks.toSettings(5, 10, 2, 9, 7))
    }

    @Test fun eachInvalidFieldIsReported() {
        assertEquals(listOf(MarketEditorChecks.ERR_PER_PLAYER), MarketEditorChecks.check(0, 48, 1, 10, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_PER_PLAYER), MarketEditorChecks.check(1001, 48, 1, 10, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_PER_PLAYER), MarketEditorChecks.check(Int.MAX_VALUE + 1L, 48, 1, 10, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_LIFETIME), MarketEditorChecks.check(20, 8761, 1, 10, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_MIN_PRICE), MarketEditorChecks.check(20, 48, 0, 10, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_MAX_PRICE), MarketEditorChecks.check(20, 48, 10, 9, 5))
        assertEquals(listOf(MarketEditorChecks.ERR_TOTAL), MarketEditorChecks.check(20, 48, 1, 10, 1_000_001))
        assertNull(MarketEditorChecks.toSettings(0, 48, 1, 10, 5))
    }

    @Test fun saveKeepsBackupUndoRestoresAndUndoTwiceRedoes() {
        val f = dir.resolve("market.json")
        val a = GtsSettings(); val b = GtsSettings(3, 5, 2, 9, 11)
        a.write(f)
        assertEquals(a, MarketEditorChecks.saveWithBackup(f, b))
        assertEquals(b, GtsSettings.load(f)); assertEquals(a, GtsSettings.load(MarketEditorChecks.backupPath(f)))
        assertEquals(b to a, MarketEditorChecks.undo(f)); assertEquals(a, GtsSettings.load(f))
        MarketEditorChecks.undo(f); assertEquals(b, GtsSettings.load(f))
    }

    @Test fun futureVersionFileIsNeverOverwrittenAndUndoWithoutBackupFails() {
        val f = dir.resolve("market.json"); val future = "{\"formatVersion\":2}"
        Files.writeString(f, future)
        assertThrows(IllegalArgumentException::class.java) { MarketEditorChecks.saveWithBackup(f, GtsSettings()) }
        assertEquals(future, Files.readString(f)); assertFalse(Files.exists(MarketEditorChecks.backupPath(f)))
        assertThrows(IllegalArgumentException::class.java) { MarketEditorChecks.undo(f) }
    }
}
