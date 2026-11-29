package com.zianblk.ziangts.v2.persistence

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.zianblk.ziangts.v2.port.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import com.zianblk.ziangts.storage.StorageFiles as Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.UUID
import org.slf4j.LoggerFactory

/**
 * Independent V2 append-only WAL adapter.
 * Unresolved entries are evidence: startup must fail closed until reconciled.
 */
class DurableTradeJournal(private val path: Path) : TradeJournalPort, AutoCloseable {
    data class Pending(val ticket: JournalTicket, val subjectId: UUID, val stage: TradeStage, val quarantined: Boolean, val reason: String?, val payload: String? = null)
    private val gson = Gson()
    private val pending = linkedMapOf<UUID, Pending>()
    private var healthy = true
    private var sequence = 0L
    private var hash = ByteArray(32)
    private val channel: FileChannel
    private val lock: java.nio.channels.FileLock

    init {
        require(!Files.exists(path.resolveSibling(path.fileName.toString()+".maintenance"))) { "trade storage maintenance in progress" }
        Files.createDirectories(path.toAbsolutePath().parent)
        channel = Files.channel(path, CREATE, READ, WRITE)
        try {
            lock = channel.tryLock() ?: error("V2 trade journal already in use")
            require(!Files.exists(path.resolveSibling(path.fileName.toString()+".maintenance"))) { "trade storage maintenance in progress" }
            replay()
        } catch (error: Exception) {
            try { channel.close() } catch (closeError: Exception) { error.addSuppressed(closeError) }
            throw error
        }
    }

    private val references by lazy { HumanReferences(path.resolveSibling("references.json"),"GTS") }
    var ownerName: (UUID)->String = { "JUGADOR" }

    /** Human references are cosmetic: a failure is logged and never blocks the market. */
    private inline fun <T> cosmetic(fallback: T, block: () -> T): T = try { block() } catch (error: Exception) {
        if (!referencesWarned) { referencesWarned = true; LoggerFactory.getLogger("Zian GTS").error("references.json unavailable; the market keeps working without human references", error) }
        fallback
    }
    private var referencesWarned = false

    override fun begin(operation:TradeOperation,subjectId:UUID,owner:UUID,ownerName:String):JournalTicket {
        val ticket=begin(operation,subjectId)
        cosmetic(Unit){references.reference(ticket.operationId,owner,if(ownerName=="JUGADOR")this.ownerName(owner) else ownerName)}
        return ticket
    }
    fun reference(operation:UUID):String =
        cosmetic("GTS-SIN-REF-"+operation.toString().take(8).uppercase()){ references.entry(operation)?.reference() ?: references.reference(operation,UUID(0,0),"LEGADO") }
    fun referenceOwner(operation:UUID):String=cosmetic("Propietario por verificar"){ references.entry(operation)?.ownerName() ?: "Propietario por verificar" }
    fun resolveReference(value:String):UUID=references.resolve(value,null)
    fun unresolved(): List<Pending> = pending.values.toList()
    fun blocksTrading(): Boolean = !healthy || pending.isNotEmpty()

    override fun begin(operation: TradeOperation, subjectId: UUID): JournalTicket {
        check(!blocksTrading()) { "V2 journal requires reconciliation" }
        val ticket = JournalTicket(UUID.randomUUID(), operation)
        append("begin", JsonObject().apply {
            addProperty("id", ticket.operationId.toString())
            addProperty("operation", operation.name)
            addProperty("subject", subjectId.toString())
        })
        return ticket
    }

    override fun stage(ticket: JournalTicket, stage: TradeStage) {
        check(ticket.operationId in pending)
        append("stage", JsonObject().apply {
            addProperty("id", ticket.operationId.toString()); addProperty("stage", stage.name)
        })
    }

    override fun attach(ticket: JournalTicket, payload: String) {
        check(ticket.operationId in pending)
        append("payload", JsonObject().apply {
            addProperty("id", ticket.operationId.toString()); addProperty("payload", payload)
        }, FRAME_VERSION_PAYLOAD)
    }

    override fun complete(ticket: JournalTicket) {
        check(ticket.operationId in pending)
        append("complete", JsonObject().apply { addProperty("id", ticket.operationId.toString()) })
    }

    /**
     * A RUNTIME_COMPLETE record means all business mutations are already durable.
     * If a process dies after that stage but before the terminal complete frame,
     * replay may safely close that ticket instead of blocking trading forever.
     */
    fun reconcileRuntimeComplete(): List<UUID> {
        val completed = pending.values
            .filter { !it.quarantined && it.stage == TradeStage.RUNTIME_COMPLETE }
            .map { it.ticket.operationId }
        completed.forEach { id ->
            val ticket = pending.getValue(id).ticket
            append("complete", JsonObject().apply {
                addProperty("id", ticket.operationId.toString())
                addProperty("reconciled", true)
            })
        }
        return completed
    }

    override fun abort(ticket: JournalTicket, reason: String) {
        check(ticket.operationId in pending)
        require(reason.isNotBlank()) { "abort reason must not be blank" }
        append("abort", JsonObject().apply {
            addProperty("id", ticket.operationId.toString()); addProperty("reason", reason)
        })
    }

    override fun quarantine(ticket: JournalTicket, reason: String) {
        check(ticket.operationId in pending)
        append("quarantine", JsonObject().apply {
            addProperty("id", ticket.operationId.toString()); addProperty("reason", reason)
        })
    }

    fun resolve(operationId: UUID, note: String) {
        check(operationId in pending)
        require(note.isNotBlank()) { "recovery note must not be blank" }
        append("resolve", JsonObject().apply {
            addProperty("id", operationId.toString()); addProperty("note", note)
        })
    }

    private fun append(kind: String, data: JsonObject, version: Int = 2) {
        check(healthy) { "trade journal write failed; requires restart/review" }
        val event = JsonObject().apply {
            addProperty("version", version); addProperty("sequence", sequence + 1)
            addProperty("kind", kind); add("data", data)
        }
        val bytes = gson.toJson(event).toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_FRAME)
        val digest = digest(hash, bytes)
        val frame = ByteBuffer.allocate(4 + bytes.size + 32).putInt(bytes.size).put(bytes).put(digest)
        frame.flip(); channel.position(channel.size())
        try {
            while (frame.hasRemaining()) channel.write(frame)
            channel.force(true)
            apply(event); sequence++; hash = digest
        } catch (error: Exception) { healthy = false; throw error }
    }

    private fun replay() {
        channel.position(0)
        while (channel.position() < channel.size()) {
            val size = ByteBuffer.allocate(4); readFully(size)
            val length = size.flip().int
            require(length in 1..MAX_FRAME) { "invalid V2 journal frame" }
            val payload = ByteBuffer.allocate(length); readFully(payload)
            val stored = ByteBuffer.allocate(32); readFully(stored)
            val next = digest(hash, payload.array())
            require(MessageDigest.isEqual(stored.array(), next)) { "V2 journal checksum mismatch" }
            val event = gson.fromJson(String(payload.array(), Charsets.UTF_8), JsonObject::class.java)
            val version = event["version"].asInt
            /* Frames v2 (legacy) have no payload frames; v3 adds them. Any other version is rejected. */
            require((version == 2 || version == FRAME_VERSION_PAYLOAD) && event["sequence"].asLong == sequence + 1)
            require(version == FRAME_VERSION_PAYLOAD || event["kind"].asString != "payload") { "payload frame requires version 3" }
            apply(event); sequence++; hash = next
        }
    }

    private fun apply(event: JsonObject) {
        val d = event.getAsJsonObject("data")
        when (event["kind"].asString) {
            "begin" -> {
                val id = UUID.fromString(d["id"].asString)
                val ticket = JournalTicket(id, TradeOperation.valueOf(d["operation"].asString))
                pending[id] = Pending(ticket, UUID.fromString(d["subject"].asString), TradeStage.PREPARED, false, null)
            }
            "stage" -> {
                val id = UUID.fromString(d["id"].asString); val old = pending.getValue(id)
                pending[id] = old.copy(stage = TradeStage.valueOf(d["stage"].asString))
            }
            "payload" -> {
                val id = UUID.fromString(d["id"].asString); val old = pending.getValue(id)
                pending[id] = old.copy(payload = d["payload"].asString)
            }
            "quarantine" -> {
                val id = UUID.fromString(d["id"].asString); val old = pending.getValue(id)
                pending[id] = old.copy(quarantined = true, reason = d["reason"].asString)
            }
            "complete", "abort", "resolve" -> require(pending.remove(UUID.fromString(d["id"].asString)) != null)
            else -> error("unknown V2 journal event")
        }
    }

    private fun readFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) require(channel.read(buffer) > 0) { "truncated V2 journal" }
    }

    fun archiveClosed(target: Path) {
        check(!blocksTrading()) { "unresolved trades cannot be compacted" }
        val original = MessageDigest.getInstance("SHA-256")
        val size = channel.size();var offset = 0L
        val buffer = ByteBuffer.allocate(65536)
        java.util.zip.GZIPOutputStream(Files.newOutputStream(target, CREATE_NEW)).use { output ->
            while (offset < size) {
                buffer.clear();val read = channel.read(buffer, offset);require(read > 0)
                original.update(buffer.array(),0,read);output.write(buffer.array(),0,read);offset += read
            }
        }
        Files.channel(target, WRITE).use { it.force(true) }
        val recovered=MessageDigest.getInstance("SHA-256");var count=0L
        java.util.zip.GZIPInputStream(Files.newInputStream(target)).use { input ->
            val bytes=ByteArray(65536)
            while(true){val read=input.read(bytes);if(read<0)break;count+=read;require(count<=size);recovered.update(bytes,0,read)}
        }
        require(count==size && MessageDigest.isEqual(original.digest(),recovered.digest())) { "trade archive differs from original" }
    }

    override fun close() { healthy = false; try { if(lock.isValid) lock.release() } finally { channel.close() } }

    companion object {
        private const val MAX_FRAME = 8 * 1024 * 1024
        private const val FRAME_VERSION_PAYLOAD = 3
        private fun digest(previous: ByteArray, bytes: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").run { update(previous); digest(bytes) }
    }
}
