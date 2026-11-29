package com.zianblk.ziangts.v2.persistence

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.zianblk.ziangts.v2.domain.PokemonEnvelope
import com.zianblk.ziangts.v2.port.ReconcileEntry
import com.zianblk.ziangts.v2.port.ReconcileKind
import com.zianblk.ziangts.v2.port.ReconciliationPort
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Append-only line log (`formatVersion` header, force() on every line). A line that is cut by a crash is ignored;
 * a newer formatVersion fails closed. At startup entries of sessions that stopped cleanly are dropped (Cobblemon
 * saved everything), the rest is compacted into a fresh file and the log continues from there.
 */
class DurableReconciliationLedger(private val path: Path, private val clock: () -> Long = System::currentTimeMillis) : ReconciliationPort, Closeable {
    private class Row(val entry: ReconcileEntry, var open: Boolean)

    override val session: UUID = UUID.randomUUID()
    private val gson = Gson()
    private val rows = LinkedHashMap<Long, Row>()
    private val byPlayer = HashMap<UUID, MutableList<Long>>()
    private val byPokemon = HashMap<UUID, MutableList<Long>>()
    private val openPerPlayer = HashMap<UUID, Int>()
    private val currentOpen = LinkedHashSet<Long>()
    private var nextSeq = 1L
    private val channel: FileChannel

    init {
        load()
        compact()
        channel = FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.APPEND)
        append(JsonObject().apply { addProperty("e", "session"); addProperty("id", session.toString()) })
    }

    @Synchronized
    override fun open(player: UUID, pokemon: UUID, ticket: UUID, kind: ReconcileKind, envelope: PokemonEnvelope?): Long {
        val seq = nextSeq
        val entry = ReconcileEntry(seq, player, pokemon, ticket, kind, session, envelope, clock())
        append(openLine(entry))
        nextSeq++
        index(Row(entry, true))
        openPerPlayer.merge(player, 1, Int::plus)
        currentOpen += seq
        return seq
    }

    @Synchronized
    override fun close(seq: Long) {
        val row = rows[seq] ?: return
        if (!row.open) return
        append(JsonObject().apply { addProperty("e", "close"); addProperty("seq", seq) })
        markClosed(row)
    }

    @Synchronized
    override fun closeAll(seqs: Collection<Long>) {
        val targets = seqs.mapNotNull { rows[it] }.filter { it.open }
        if (targets.isEmpty()) return
        val text = targets.joinToString("") { gson.toJson(JsonObject().apply { addProperty("e", "close"); addProperty("seq", it.entry.seq) }) + "\n" }
        write(text)
        targets.forEach { markClosed(it) }
    }

    private fun markClosed(row: Row) {
        row.open = false
        currentOpen.remove(row.entry.seq)
        openPerPlayer.computeIfPresent(row.entry.player) { _, n -> if (n <= 1) null else n - 1 }
    }

    @Synchronized
    override fun hasOpen(player: UUID): Boolean = openPerPlayer.containsKey(player)

    @Synchronized
    override fun openFor(player: UUID): List<ReconcileEntry> =
        byPlayer[player].orEmpty().mapNotNull { rows[it] }.filter { it.open }.map { it.entry }

    @Synchronized
    override fun later(entry: ReconcileEntry): List<ReconcileEntry> =
        byPokemon[entry.pokemon].orEmpty().filter { it > entry.seq }.mapNotNull { rows[it]?.entry }

    @Synchronized
    override fun expiredCurrent(beforeMs: Long, limit: Int): List<ReconcileEntry> {
        val out = ArrayList<ReconcileEntry>()
        for (seq in currentOpen) {
            val entry = rows[seq]?.entry ?: continue
            if (entry.at >= beforeMs || out.size >= limit) break
            out += entry
        }
        return out
    }

    @Synchronized
    override fun allOpen(limit: Int): List<ReconcileEntry> = rows.values.asSequence().filter { it.open }.map { it.entry }.take(limit).toList()

    @Synchronized
    override fun openCount(): Int = rows.values.count { it.open }

    /** Marks this session as cleanly stopped: the next start drops its entries. */
    @Synchronized
    fun cleanStop() = append(JsonObject().apply { addProperty("e", "stop"); addProperty("id", session.toString()) })

    @Synchronized
    override fun close() { channel.close() }

    private fun index(row: Row) {
        rows[row.entry.seq] = row
        byPlayer.getOrPut(row.entry.player) { mutableListOf() }.add(row.entry.seq)
        byPokemon.getOrPut(row.entry.pokemon) { mutableListOf() }.add(row.entry.seq)
    }

    private fun openLine(e: ReconcileEntry) = JsonObject().apply {
        addProperty("e", "open"); addProperty("seq", e.seq); addProperty("player", e.player.toString())
        addProperty("pokemon", e.pokemon.toString()); addProperty("ticket", e.ticket.toString())
        addProperty("kind", e.kind.name); addProperty("session", e.session.toString()); addProperty("at", e.at)
        if (e.envelope != null) addProperty("envelope", gson.toJson(e.envelope))
    }

    private fun append(line: JsonObject) = write(gson.toJson(line) + "\n")

    private fun write(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val b = ByteBuffer.wrap(bytes)
        while (b.hasRemaining()) channel.write(b)
        channel.force(true)
    }

    private fun load() {
        if (!Files.exists(path)) return
        val text = Files.readString(path, Charsets.UTF_8)
        val end = text.lastIndexOf('\n')
        if (end < 0) return
        val stopped = HashSet<UUID>()
        var first = true
        for (line in text.substring(0, end).split("\n")) {
            if (line.isBlank()) continue
            val json = try { JsonParser.parseString(line).asJsonObject } catch (_: Exception) { continue }
            if (first) {
                first = false
                json["formatVersion"]?.let {
                    require(it.asInt <= FORMAT_VERSION) { "reconciliation log formatVersion ${it.asInt} is newer than $FORMAT_VERSION; file left untouched" }
                    continue
                }
            }
            try {
                when (json["e"]?.asString) {
                    "stop" -> stopped += UUID.fromString(json["id"].asString)
                    "open" -> {
                        val seq = json["seq"].asLong
                        val env = json["envelope"]?.asString?.let { gson.fromJson(it, PokemonEnvelope::class.java) }
                        index(Row(ReconcileEntry(seq, UUID.fromString(json["player"].asString), UUID.fromString(json["pokemon"].asString),
                            UUID.fromString(json["ticket"].asString), ReconcileKind.valueOf(json["kind"].asString),
                            UUID.fromString(json["session"].asString), env, json["at"]?.asLong ?: 0L), true))
                        nextSeq = maxOf(nextSeq, seq + 1)
                    }
                    "close" -> rows[json["seq"].asLong]?.open = false
                    else -> Unit
                }
            } catch (_: Exception) { /* tolerant reader: a line it cannot understand is skipped */ }
        }
        val dropped = rows.values.filter { it.entry.session in stopped }.map { it.entry.seq }.toSet()
        dropped.forEach { rows.remove(it) }
        val now = clock()
        /* Entries from before `at` existed get their age counted from now. */
        rows.replaceAll { _, row -> if (row.entry.at == 0L) Row(row.entry.copy(at = now), row.open) else row }
        for (row in rows.values) {
            if (row.open && now - row.entry.at > MAX_AGE_MS) {
                row.open = false
                LOG.warn("[ZIAN-AUDIT] reconciliation entry {} of player {} (pokemon {}, {}) closed after {} days without the player returning",
                    row.entry.seq, row.entry.player, row.entry.pokemon, row.entry.kind, MAX_AGE_MS / DAY_MS)
            }
        }
        /* A closed entry is only evidence while an older OPEN entry of the same Pokemon can still be reconciled against it. */
        val minOpenByPokemon = HashMap<UUID, Long>()
        rows.values.filter { it.open }.forEach { minOpenByPokemon.merge(it.entry.pokemon, it.entry.seq, ::minOf) }
        rows.values.removeIf { !it.open && (minOpenByPokemon[it.entry.pokemon]?.let { min -> it.entry.seq < min } ?: true) }
        byPlayer.clear(); byPokemon.clear(); openPerPlayer.clear()
        rows.values.forEach {
            if (it.open) openPerPlayer.merge(it.entry.player, 1, Int::plus)
            byPlayer.getOrPut(it.entry.player) { mutableListOf() }.add(it.entry.seq)
            byPokemon.getOrPut(it.entry.pokemon) { mutableListOf() }.add(it.entry.seq)
        }
    }

    private fun compact() {
        Files.createDirectories(path.toAbsolutePath().parent)
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        val out = StringBuilder()
        out.append(gson.toJson(JsonObject().apply { addProperty("formatVersion", FORMAT_VERSION) })).append('\n')
        rows.values.forEach {
            out.append(gson.toJson(openLine(it.entry))).append('\n')
            if (!it.open) out.append(gson.toJson(JsonObject().apply { addProperty("e", "close"); addProperty("seq", it.entry.seq) })).append('\n')
        }
        FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            val b = ByteBuffer.wrap(out.toString().toByteArray(Charsets.UTF_8))
            while (b.hasRemaining()) it.write(b)
            it.force(true)
        }
        try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING) }
    }

    /** Admin: closes one open entry by hand. */
    @Synchronized
    fun closeManual(seq: Long): Boolean {
        val row = rows[seq] ?: return false
        if (!row.open) return false
        close(seq)
        LOG.warn("[ZIAN-AUDIT] reconciliation entry {} of player {} closed by hand", seq, row.entry.player)
        return true
    }

    companion object {
        const val FORMAT_VERSION = 1
        private const val DAY_MS = 86_400_000L
        const val MAX_AGE_MS = 90 * DAY_MS
        private val LOG = org.slf4j.LoggerFactory.getLogger("Zian GTS")
    }
}
