package com.zianblk.ziangts.v2.port

import com.zianblk.ziangts.v2.domain.PokemonEnvelope
import java.util.UUID

/** REMOVED: the GTS took the Pokemon from the player. DELIVERED: the GTS gave it to the player (envelope kept). */
enum class ReconcileKind { REMOVED, DELIVERED }

data class ReconcileEntry(
    val seq: Long,
    val player: UUID,
    val pokemon: UUID,
    val ticket: UUID,
    val kind: ReconcileKind,
    val session: UUID,
    val envelope: PokemonEnvelope?,
    val at: Long = 0
)

/**
 * Cobblemon saves party/PC later than the market writes. Every Pokemon movement is noted here BEFORE the effect,
 * so after a crash the player's store can be checked by Pokemon UUID when they connect.
 */
interface ReconciliationPort {
    /** Identifies this server process; entries of another session that did not stop cleanly are "crashed". */
    val session: UUID

    /** Must persist durably or throw. Returns the entry sequence. */
    fun open(player: UUID, pokemon: UUID, ticket: UUID, kind: ReconcileKind, envelope: PokemonEnvelope?): Long
    fun close(seq: Long)

    /** Closes several entries with a single append-only write. */
    fun closeAll(seqs: Collection<Long>) { seqs.forEach { close(it) } }

    /** In-memory map lookup only: a player without open entries costs nothing on connect. */
    fun hasOpen(player: UUID): Boolean
    fun openFor(player: UUID): List<ReconcileEntry>

    /** Entries (open or closed) for the same Pokemon recorded after [entry]. */
    fun later(entry: ReconcileEntry): List<ReconcileEntry>
    fun openCount(): Int

    /** Open entries of THIS session recorded before [beforeMs], oldest first, at most [limit]. Cheap: only looks at the head. */
    fun expiredCurrent(beforeMs: Long, limit: Int): List<ReconcileEntry>

    /** Oldest open entries (admin listing). */
    fun allOpen(limit: Int): List<ReconcileEntry>
}
