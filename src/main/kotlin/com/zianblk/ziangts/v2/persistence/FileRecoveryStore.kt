package com.zianblk.ziangts.v2.persistence

import com.zianblk.ziangts.v2.port.RecoveryPort
import com.zianblk.ziangts.v2.port.RecoveryRecord
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardOpenOption
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Writes `<dir>/<ticket>.json` with tmp + atomic move, same pattern as DurableMarketStore. */
class FileRecoveryStore(private val dir: Path) : RecoveryPort {
    override fun dump(record: RecoveryRecord) = write("${record.ticket.operationId}.json", record.toJson())

    /** In-transit evidence recovered from the WAL of an unresolved ticket; never overwrites an existing dump. */
    fun dumpEvidence(ticketId: java.util.UUID, json: String) {
        if (!Files.exists(dir.resolve("$ticketId.wal.json"))) write("$ticketId.wal.json", json)
    }

    private fun write(name: String, json: String) {
        Files.createDirectories(dir)
        val target = dir.resolve(name)
        val tmp = dir.resolve("$name.tmp")
        Files.newByteChannel(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            val b = ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8))
            while (b.hasRemaining()) it.write(b)
            (it as FileChannel).force(true)
        }
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
