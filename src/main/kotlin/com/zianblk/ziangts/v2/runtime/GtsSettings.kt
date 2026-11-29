package com.zianblk.ziangts.v2.runtime

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Duration

/**
 * Market limits that used to be hardcoded. Defaults equal the previous behaviour
 * (maxTotalOffers is new: the market had no global cap before).
 */
data class GtsSettings(
    val maxOffersPerPlayer: Int = 20,
    val offerLifetimeHours: Long = 48,
    val minPrice: Long = 1,
    val maxPrice: Long = Long.MAX_VALUE,
    val maxTotalOffers: Int = 20_000
) {
    init {
        require(maxOffersPerPlayer in 1..1000) { "maxOffersPerPlayer must be between 1 and 1000" }
        require(offerLifetimeHours in 1..(24 * 365)) { "offerLifetimeHours must be between 1 and 8760" }
        require(minPrice >= 1 && maxPrice >= minPrice) { "minPrice must be >= 1 and maxPrice >= minPrice" }
        require(maxTotalOffers in 1..1_000_000) { "maxTotalOffers must be between 1 and 1000000" }
    }

    val offerLifetime: Duration get() = Duration.ofHours(offerLifetimeHours)

    companion object {
        const val FORMAT_VERSION = 1

        /** Reads the file, creating it with defaults when absent. A newer or invalid file fails closed and is never overwritten. */
        fun load(path: Path): GtsSettings {
            if (!Files.exists(path)) {
                GtsSettings().write(path)
                return GtsSettings()
            }
            val json = JsonParser.parseString(Files.readString(path, Charsets.UTF_8)).asJsonObject
            val version = json["formatVersion"]?.asInt ?: 1
            require(version in 1..FORMAT_VERSION) { "market config formatVersion $version is not supported (newer than $FORMAT_VERSION); file left untouched" }
            val d = GtsSettings()
            return GtsSettings(
                json["maxOffersPerPlayer"]?.asInt ?: d.maxOffersPerPlayer,
                json["offerLifetimeHours"]?.asLong ?: d.offerLifetimeHours,
                json["minPrice"]?.asLong ?: d.minPrice,
                json["maxPrice"]?.asLong ?: d.maxPrice,
                json["maxTotalOffers"]?.asInt ?: d.maxTotalOffers
            )
        }
    }

    fun write(path: Path) {
        Files.createDirectories(path.toAbsolutePath().parent)
        val json = JsonObject().apply {
            addProperty("formatVersion", FORMAT_VERSION)
            addProperty("maxOffersPerPlayer", maxOffersPerPlayer)
            addProperty("offerLifetimeHours", offerLifetimeHours)
            addProperty("minPrice", minPrice)
            addProperty("maxPrice", maxPrice)
            addProperty("maxTotalOffers", maxTotalOffers)
        }
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            val b = ByteBuffer.wrap(GsonBuilder().setPrettyPrinting().create().toJson(json).toByteArray(Charsets.UTF_8))
            while (b.hasRemaining()) it.write(b)
            it.force(true)
        }
        try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING) }
    }
}
