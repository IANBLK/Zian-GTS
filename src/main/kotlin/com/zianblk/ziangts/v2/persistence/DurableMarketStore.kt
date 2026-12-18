package com.zianblk.ziangts.v2.persistence

import com.zianblk.ziangts.v2.domain.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import com.zianblk.ziangts.storage.StorageFiles as Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32

/**
 * Durable V2 market store used in production by ZianGtsV2Runtime (`market-v2.state`).
 * Every mutation is persisted before returning and rolled back in memory if the write fails.
 * Mutations append one CRC-protected line to `<name>.journal` (fsync before returning); the full
 * snapshot is rewritten only at checkpoints (load, every [CHECKPOINT_LINES] lines, close).
 */
class DurableMarketStore(private val path: Path) : OfferBook, ProceedsStore, AutoCloseable {
    private val offers = linkedMapOf<OfferId, TradeOffer>()
    private val proceeds = linkedMapOf<Pair<UUID, ProceedsKey>, Long>()

    /* Linea serializada por oferta: las ofertas son inmutables, asi que es funcion pura de la oferta. */
    private val lineCache = HashMap<OfferId, String>()

    private val journalPath: Path = path.resolveSibling(path.fileName.toString().removeSuffix(".state") + ".journal")
    private var seq = 0L
    private var journal: FileChannel? = null
    private var journalPos = 0L
    private var journalLines = 0
    private var broken: Exception? = null
    private var closed = false

    /* Gancho de pruebas: se llama con "write" o "truncate" antes de la operacion real y puede lanzar. */
    internal var faultHook: ((String) -> Unit)? = null

    init { load() }

    override fun find(id: OfferId) = offers[id]
    override fun containsPokemon(pokemonId: UUID) = offers.values.any { it.pokemon.pokemonId == pokemonId }
    override fun countOwnedBy(owner: UUID) = offers.values.count { it.owner.playerId == owner }
    override fun all() = offers.values.toList()
    override fun size() = offers.size

    override fun add(offer: TradeOffer) {
        checkWritable()
        require(offer.id !in offers)
        require(!containsPokemon(offer.pokemon.pokemonId))
        offers[offer.id] = offer
        val line = lineCache.getOrPut(offer.id) { offerLine(offer) }
        persistOrRollback("A", line.substring(2)) { offers.remove(offer.id); lineCache.remove(offer.id) }
    }

    override fun remove(id: OfferId): TradeOffer? {
        checkWritable()
        val old = offers.remove(id) ?: return null
        lineCache.remove(id)
        persistOrRollback("R", id.value.toString()) { offers[id] = old }
        return old
    }

    override fun balance(owner: UUID, key: ProceedsKey) = proceeds[owner to key] ?: 0L

    override fun credit(owner: UUID, key: ProceedsKey, amount: Long) {
        checkWritable()
        require(amount > 0)
        val pair = owner to key
        val old = proceeds[pair]
        proceeds[pair] = Math.addExact(old ?: 0L, amount)
        persistOrRollback("C", proceedsBody(owner, key, amount)) { if (old == null) proceeds.remove(pair) else proceeds[pair] = old }
    }

    override fun debit(owner: UUID, key: ProceedsKey, amount: Long) {
        checkWritable()
        require(amount > 0)
        val pair = owner to key
        val old = balance(owner, key)
        require(old >= amount)
        val next = old - amount
        if (next == 0L) proceeds.remove(pair) else proceeds[pair] = next
        persistOrRollback("D", proceedsBody(owner, key, amount)) { proceeds[pair] = old }
    }

    override fun balances(owner: UUID): Map<ProceedsKey, Long> =
        proceeds.filterKeys { it.first == owner }.mapKeys { it.key.second }

    private fun proceedsBody(owner: UUID, key: ProceedsKey, amount: Long) = "$owner|${key.adapter}|${key.currency}|$amount"

    private fun checkWritable() {
        if (closed) throw IllegalStateException("market store is closed")
        broken?.let { throw IllegalStateException("market journal is broken; restart the server", it) }
    }

    private fun persistOrRollback(kind: String, body: String, rollback: () -> Unit) {
        try { append(kind, body) } catch (e: Exception) { rollback(); throw e }
        if (journalLines >= CHECKPOINT_LINES) tryCheckpoint()
    }

    private fun crcHex(text: String) = CRC32().also { it.update(text.toByteArray(Charsets.UTF_8)) }.value.toString(16)

    private fun openJournal(): FileChannel {
        journal?.let { return it }
        Files.createDirectories(journalPath.toAbsolutePath().parent)
        val existed = Files.exists(journalPath)
        val ch = Files.channel(journalPath, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
        if (!existed && !System.getProperty("os.name", "").lowercase().startsWith("windows")) {
            Files.channel(journalPath.toAbsolutePath().parent, StandardOpenOption.READ).use { it.force(true) }
        }
        journal = ch
        return ch
    }

    private fun append(kind: String, body: String) {
        val next = seq + 1
        val head = "$kind|$next|$body"
        val bytes = "$head|${crcHex(head)}\n".toByteArray(Charsets.UTF_8)
        val ch = openJournal()
        try {
            faultHook?.invoke("write")
            val b = ByteBuffer.wrap(bytes)
            var at = journalPos
            while (b.hasRemaining()) at += ch.write(b, at)
            ch.force(false)
        } catch (e: Exception) {
            try {
                faultHook?.invoke("truncate")
                ch.truncate(journalPos)
                ch.force(false)
            } catch (t: Exception) {
                e.addSuppressed(t)
                broken = e
            }
            throw e
        }
        seq = next
        journalPos += bytes.size
        journalLines++
    }

    /* Escribe la instantanea completa y vacia el diario; si muere entre ambos, el seq de la cabecera evita reaplicar. */
    private fun checkpoint() {
        persist()
        val ch = openJournal()
        ch.truncate(0)
        ch.force(false)
        journalPos = 0
        journalLines = 0
    }

    private fun tryCheckpoint() {
        try { checkpoint() } catch (e: Exception) { LOG.error("GTS market checkpoint failed; the journal keeps every operation", e) }
    }

    override fun close() {
        if (closed) return
        if (broken == null && journalLines > 0) tryCheckpoint()
        closed = true
        try { journal?.close() } catch (e: Exception) { LOG.error("GTS market journal close failed", e) }
        journal = null
    }

    private fun persist() {
        Files.createDirectories(path.toAbsolutePath().parent)
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        val bytes = serialize().toByteArray(Charsets.UTF_8)
        Files.channel(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            var b = ByteBuffer.wrap(bytes)
            while (b.hasRemaining()) it.write(b)
            it.force(true)
        }
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
        if (!System.getProperty("os.name", "").lowercase().startsWith("windows")) {
            Files.channel(path.toAbsolutePath().parent, StandardOpenOption.READ).use { it.force(true) }
        }
    }

    private fun serialize(useCache: Boolean = true): String {
        val sb = StringBuilder(64 + offers.size * 1200)
        sb.append("ZIANGTS_V2|4|").append(seq).append('\n')
        offers.values.forEach { o ->
            sb.append(if (useCache) lineCache.getOrPut(o.id) { offerLine(o) } else offerLine(o)).append('\n')
        }
        proceeds.forEach { (pair, amount) ->
            sb.append("P|").append(pair.first).append('|').append(pair.second.adapter).append('|')
                .append(pair.second.currency).append('|').append(amount).append('\n')
        }
        return sb.toString()
    }

    internal fun serializeForTest(useCache: Boolean) = serialize(useCache)

    private fun offerLine(o: TradeOffer) = listOf("O", o.id.value, o.owner.playerId, enc(o.owner.displayName),
        o.payment.adapter, o.payment.currency, o.payment.amount, o.pokemon.pokemonId,
        enc(o.pokemon.species), o.pokemon.level, o.pokemon.shiny, o.pokemon.alpha,
        enc(o.pokemon.serialized), o.publishedAt.toEpochMilli(), o.expiresAt.toEpochMilli(),
        enc(o.pokemon.gender), enc(o.pokemon.nature), enc(o.pokemon.ability),
        enc(o.pokemon.ivs.joinToString(",")), enc(o.pokemon.moves.joinToString("\u0000")),
        o.pokemon.legendary).joinToString("|")

    private fun parseOffer(p: List<String>, version: Int): TradeOffer {
        require((version == 1 && p.size == 15) || (version >= 2 && p.size == 21))
        return TradeOffer(OfferId(UUID.fromString(p[1])),
            OfferOwner(UUID.fromString(p[2]), dec(p[3])),
            PaymentSpec(p[4], p[5], p[6].toLong()),
            PokemonEnvelope(
                pokemonId = UUID.fromString(p[7]), species = if (version >= 3) dec(p[8]) else p[8], level = p[9].toInt(),
                shiny = p[10].toBooleanStrict(), alpha = p[11].toBooleanStrict(),
                serialized = dec(p[12]),
                gender = if (version >= 2) dec(p[15]) else "UNKNOWN",
                nature = if (version >= 2) dec(p[16]) else "unknown",
                ability = if (version >= 2) dec(p[17]) else "unknown",
                ivs = if (version >= 2) dec(p[18]).split(",").filter { it.isNotBlank() }.map { it.toInt() }.let { if (it.size == 6) it else List(6) { 0 } } else List(6) { 0 },
                moves = if (version >= 2) dec(p[19]).split("\u0000").filter { it.isNotBlank() } else emptyList(),
                legendary = if (version >= 2) p[20].toBooleanStrict() else isLegendarySpecies(p[8])
            ),
            Instant.ofEpochMilli(p[13].toLong()), Instant.ofEpochMilli(p[14].toLong()))
    }

    private fun load() {
        var snapV4 = false
        val hasState = Files.exists(path)
        if (hasState) {
            val lines = Files.readAllLines(path, Charsets.UTF_8)
            val head = lines.firstOrNull()
            val version = when {
                head == "ZIANGTS_V2|1" -> 1
                head == "ZIANGTS_V2|2" -> 2
                head == "ZIANGTS_V2|3" -> 3
                head != null && head.startsWith("ZIANGTS_V2|4|") -> {
                    seq = head.substring("ZIANGTS_V2|4|".length).toLongOrNull()?.takeIf { it >= 0 }
                        ?: throw IllegalArgumentException("unsupported/corrupt V2 market store")
                    snapV4 = true
                    4
                }
                else -> throw IllegalArgumentException("unsupported/corrupt V2 market store")
            }
            val seenPokemon = HashSet<UUID>()
            lines.drop(1).filter { it.isNotBlank() }.forEach { line ->
                val p = line.split("|")
                when (p[0]) {
                    "O" -> {
                        val offer = parseOffer(p, version)
                        require(offer.id !in offers && seenPokemon.add(offer.pokemon.pokemonId))
                        offers[offer.id] = offer
                    }
                    "P" -> {
                        require(p.size == 5)
                        val pair = UUID.fromString(p[1]) to ProceedsKey(p[2], p[3])
                        require(pair !in proceeds)
                        proceeds[pair] = p[4].toLong().also { require(it > 0) }
                    }
                    else -> error("unknown V2 market record")
                }
            }
        }
        val snapSeq = seq
        var validLen = 0L
        var discarded = false
        var count = 0
        if (Files.exists(journalPath)) {
            val text = String(Files.readAllBytes(journalPath), Charsets.UTF_8)
            val parts = text.split("\n")
            val complete = parts.dropLast(1)
            discarded = parts.last().isNotEmpty()
            var prev = 0L
            complete.forEachIndexed { i, line ->
                val cut = line.lastIndexOf('|')
                if (cut < 0 || crcHex(line.substring(0, cut)) != line.substring(cut + 1)) {
                    require(i == complete.size - 1 && !discarded) { "corrupt GTS market journal line ${i + 1}" }
                    discarded = true
                    return@forEachIndexed
                }
                val p = line.substring(0, cut).split("|")
                val n = p[1].toLong()
                require(n > prev) { "GTS market journal sequence is not increasing" }
                prev = n
                validLen += line.toByteArray(Charsets.UTF_8).size + 1
                count++
                if (n > snapSeq) { applyJournal(p); seq = n }
            }
        }
        journalPos = validLen
        journalLines = count
        if (hasState && !snapV4 || count > 0 || discarded) {
            try { checkpoint() } catch (e: Exception) {
                LOG.error("GTS market checkpoint at load failed; the journal keeps every operation", e)
                if (discarded) try {
                    faultHook?.invoke("truncate")
                    openJournal().also { it.truncate(validLen); it.force(false) }
                } catch (t: Exception) { e.addSuppressed(t); broken = e }
            }
        }
    }

    private fun applyJournal(p: List<String>) {
        when (p[0]) {
            "A" -> {
                require(p.size == 22)
                val offer = parseOffer(listOf("O") + p.drop(2), 3)
                require(offer.id !in offers && !containsPokemon(offer.pokemon.pokemonId))
                offers[offer.id] = offer
            }
            "R" -> { require(p.size == 3); require(offers.remove(OfferId(UUID.fromString(p[2]))) != null) }
            "C", "D" -> {
                require(p.size == 6)
                val pair = UUID.fromString(p[2]) to ProceedsKey(p[3], p[4])
                val amount = p[5].toLong()
                require(amount > 0)
                val old = proceeds[pair] ?: 0L
                val next = if (p[0] == "C") Math.addExact(old, amount) else { require(old >= amount); old - amount }
                if (next == 0L) proceeds.remove(pair) else proceeds[pair] = next
            }
            else -> error("unknown GTS market journal record")
        }
    }

    private fun enc(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun dec(s: String) = String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

    private companion object {
        const val CHECKPOINT_LINES = 256
        val LOG: org.slf4j.Logger = org.slf4j.LoggerFactory.getLogger("ZianGTS")
    }
}
