package com.zianblk.ziangts.v2.runtime

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Pure range checks shared by the editor screen (live) and the server (authoritative). Each error is a lang key. */
object MarketEditorChecks {
    const val ERR_PER_PLAYER = "ziangts.editor.err.per_player"
    const val ERR_LIFETIME = "ziangts.editor.err.lifetime"
    const val ERR_MIN_PRICE = "ziangts.editor.err.min_price"
    const val ERR_MAX_PRICE = "ziangts.editor.err.max_price"
    const val ERR_TOTAL = "ziangts.editor.err.total"

    /** Raw longs so out-of-Int values from the wire are rejected instead of wrapping. */
    fun check(maxOffersPerPlayer: Long, offerLifetimeHours: Long, minPrice: Long, maxPrice: Long, maxTotalOffers: Long): List<String> = buildList {
        if (maxOffersPerPlayer !in 1..1000) add(ERR_PER_PLAYER)
        if (offerLifetimeHours !in 1..(24 * 365)) add(ERR_LIFETIME)
        if (minPrice < 1) add(ERR_MIN_PRICE)
        if (maxPrice < minPrice) add(ERR_MAX_PRICE)
        if (maxTotalOffers !in 1..1_000_000) add(ERR_TOTAL)
    }

    /** Null when the values are valid. */
    fun toSettings(maxOffersPerPlayer: Long, offerLifetimeHours: Long, minPrice: Long, maxPrice: Long, maxTotalOffers: Long): GtsSettings? =
        if (check(maxOffersPerPlayer, offerLifetimeHours, minPrice, maxPrice, maxTotalOffers).isNotEmpty()) null
        else GtsSettings(maxOffersPerPlayer.toInt(), offerLifetimeHours, minPrice, maxPrice, maxTotalOffers.toInt())

    fun backupPath(path: Path): Path = path.resolveSibling(path.fileName.toString() + ".bak")

    /**
     * Writes [new] over [path] keeping the previous file as .bak. Fails closed (throws, nothing written)
     * if the current file is unreadable or from a newer format. Returns the previous settings.
     */
    fun saveWithBackup(path: Path, new: GtsSettings): GtsSettings {
        val before = GtsSettings.load(path)
        Files.copy(path, backupPath(path), StandardCopyOption.REPLACE_EXISTING)
        new.write(path)
        return before
    }

    /** Restores the .bak (validated by GtsSettings.load); the current file becomes the new .bak, so undo twice redoes. */
    fun undo(path: Path): Pair<GtsSettings, GtsSettings> {
        val bak = backupPath(path)
        require(Files.exists(bak)) { "no backup" }
        val restored = GtsSettings.load(bak)
        return try {
            saveWithBackup(path, restored) to restored
        } catch (failure: Exception) {
            // saveWithBackup may have overwritten the .bak before failing: put the copy being restored back
            runCatching { restored.write(bak) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }
}
