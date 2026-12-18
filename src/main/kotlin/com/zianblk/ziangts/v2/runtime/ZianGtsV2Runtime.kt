package com.zianblk.ziangts.v2.runtime

import com.zianblk.ziangts.ZianGts
import com.zianblk.ziangts.v2.application.TradeEngine
import com.zianblk.ziangts.v2.persistence.DurableMarketStore
import com.zianblk.ziangts.v2.persistence.DurableHistoryStore
import com.zianblk.ziangts.v2.persistence.DurableTradeJournal
import com.zianblk.ziangts.v2.domain.MarketQuery
import com.zianblk.ziangts.v2.domain.MarketView
import com.zianblk.ziangts.v2.domain.MarketScreenRequest
import com.zianblk.ziangts.v2.domain.MarketScreenModel
import com.zianblk.ziangts.v2.domain.query
import com.zianblk.ziangts.v2.domain.screen
import com.zianblk.ziangts.v2.port.TradeHistoryRecord
import com.zianblk.ziangts.v2.domain.ProceedsKey
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.storage.LevelResource
import java.time.Clock

/**
 * Server-scoped V2 composition root.
 *
 * No trading is exposed when durable state cannot be opened or when the journal
 * contains unresolved evidence from a previous process.
 */
object ZianGtsV2Runtime {
    data class Context(
        val market: DurableMarketStore,
        val journal: DurableTradeJournal,
        val engine: TradeEngine,
        val history: DurableHistoryStore,
        val pokemon: CobblemonPokemonPort,
        val reconciler: com.zianblk.ziangts.v2.application.Reconciler
    )

    @Volatile private var context: Context? = null
    @Volatile private var blockedJournal: DurableTradeJournal? = null
    @Volatile private var blockedReason: String? = "V2 runtime not started"
    @Volatile private var ownerServer: MinecraftServer? = null
    @Volatile private var currentSettings: GtsSettings? = null
    @Volatile private var ledger: com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger? = null
    private const val OPEN_ENTRIES_WARN = 1000
    private const val RECONCILE_PER_TICK = 2

    @Synchronized
    fun start(server: MinecraftServer) {
        if (!mayStart(context != null, blockedJournal != null)) {
            if (blockedJournal != null) {
                ZianGts.LOGGER.warn("Zian GTS V2 start ignored because a blocked/recovery journal is already owned by this process.")
            }
            return
        }
        check(server.isSameThread) { "Zian GTS V2 runtime must start on the server thread" }
        ownerServer = server
        val root = server.getWorldPath(LevelResource.ROOT).resolve("ziangts-v2")
        var journal: DurableTradeJournal? = null
        var history: DurableHistoryStore? = null
        var openedMarket: DurableMarketStore? = null
        try {
            // Keep the server running, but do not expose a market on an uninspected wallet version.
            val avecoinsVersion = AvecoinsWallet.verifyContract()
            val settings = GtsSettings.load(settingsPath())
            currentSettings = settings
            val market = DurableMarketStore(root.resolve("market-v2.state"))
            openedMarket = market
            journal = DurableTradeJournal(root.resolve("transactions-v2.wal"))
            journal.ownerName={id -> server.profileCache?.get(id)?.map{it.name}?.orElse("JUGADOR") ?: "JUGADOR"}
            if (journal.blocksTrading()) {
                val reconciled = journal.reconcileRuntimeComplete()
                if (reconciled.isNotEmpty()) {
                    ZianGts.LOGGER.warn(
                        "Zian GTS V2 reconciled {} transaction(s) that were durably at RUNTIME_COMPLETE after the previous process stopped.",
                        reconciled.size
                    )
                }
            }
            if (journal.blocksTrading()) {
                blockedJournal = journal
                blockedReason = "unresolved transaction journal"
                ZianGts.LOGGER.error(
                    "Zian GTS V2 trading blocked: {} unresolved transaction(s). Inspect recovery evidence before resolving.",
                    journal.unresolved().size
                )
                dumpWalEvidence(root.resolve("recovery"), journal)
                closeMarketQuietly(market)
                return
            }
            val pokemon = CobblemonPokemonPort(server)
            val opened = com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger(root.resolve("reconciliation-v1.log"))
            ledger = opened
            if (opened.openCount() > OPEN_ENTRIES_WARN) ZianGts.LOGGER.warn("[ZIAN-AUDIT] {} open GTS reconciliation entries; check for crashes or stuck players", opened.openCount())
            val economy = AvecoinsEconomyPort()
            history = DurableHistoryStore(root.resolve("history-v2.wal"))
            val engine = TradeEngine(
                market,
                pokemon,
                economy,
                market,
                journal,
                Clock.systemUTC(),
                history,
                maxOffersPerPlayer = settings.maxOffersPerPlayer,
                offerLifetime = settings.offerLifetime,
                maxTotalOffers = settings.maxTotalOffers,
                minPrice = settings.minPrice,
                maxPrice = settings.maxPrice,
                mutationThreadCheck = { server.isSameThread },
                recovery = com.zianblk.ziangts.v2.persistence.FileRecoveryStore(root.resolve("recovery")),
                ledger = opened
            )
            val reconciler = com.zianblk.ziangts.v2.application.Reconciler(opened, pokemon, market, { onReconciled(server, it) }, { saveWindowMs() })
            context = Context(market, journal, engine, history, pokemon, reconciler)
            blockedJournal = null
            blockedReason = null
            ZianGts.LOGGER.info("Zian GTS V2 runtime ready at {} with AVECOINS {}", root, avecoinsVersion)
        } catch (error: Exception) {
            context = null
            openedMarket?.let { closeMarketQuietly(it) }
            try { ledger?.close() } catch (closeError: Exception) { error.addSuppressed(closeError) }
            ledger = null
            // Preserve an opened journal for recovery visibility and to retain single ownership
            // of its file lock. Other partially opened resources are closed independently.
            if (journal != null) {
                blockedJournal = journal
                ZianGts.LOGGER.error(
                    "Zian GTS V2 retained the opened transaction journal after startup failure; recovery evidence remains inspectable and the WAL lock stays single-owned."
                )
            }
            if (history != null) {
                try {
                    history.close()
                } catch (closeError: Exception) {
                    error.addSuppressed(closeError)
                }
            }
            blockedReason = error.message ?: "runtime initialization failed: ${error.javaClass.simpleName}"
            ZianGts.LOGGER.error("Zian GTS V2 failed closed during startup; trading remains unavailable.", error)
        }
    }

    private fun closeMarketQuietly(market: DurableMarketStore) {
        try { market.close() } catch (error: Exception) { ZianGts.LOGGER.error("Zian GTS V2 market close failed", error) }
    }

    @Synchronized
    fun stop(server: MinecraftServer) {
        check(server.isSameThread) { "Zian GTS V2 runtime must stop on the server thread" }
        val current = context
        val blocked = blockedJournal
        context = null
        blockedJournal = null
        blockedReason = "V2 runtime stopped"
        ownerServer = null
        if (current != null) {
            closeMarketQuietly(current.market)
            val closeFailure = closeRuntimeResources(current.history, current.journal)
            if (closeFailure == null) {
                ZianGts.LOGGER.info("Zian GTS V2 runtime closed cleanly")
            } else {
                ZianGts.LOGGER.error("Zian GTS V2 runtime resource close failed", closeFailure)
            }
        }
        if (blocked != null) {
            try { blocked.close() } catch (error: Exception) {
                ZianGts.LOGGER.error("Zian GTS V2 blocked journal close failed", error)
            }
        }
    }

    /**
     * Hot quarantine: an operation left the journal with unresolved evidence while trading was open.
     * Trading closes at once (same state as a blocked start) and every connected admin is told.
     */
    @Synchronized
    fun checkQuarantine(server: MinecraftServer) {
        val current = context ?: return
        if (!shouldBlock(true, current.journal.blocksTrading())) return
        context = null
        blockedJournal = current.journal
        blockedReason = "unresolved transaction journal"
        ZianGts.LOGGER.error("Zian GTS V2 trading blocked at runtime: {} unresolved transaction(s).", current.journal.unresolved().size)
        try { current.history.close() } catch (error: Exception) { ZianGts.LOGGER.error("Zian GTS V2 history close failed after hot quarantine", error) }
        closeMarketQuietly(current.market)
        dumpWalEvidence(server.getWorldPath(LevelResource.ROOT).resolve("ziangts-v2").resolve("recovery"), current.journal)
        server.playerList.players.forEach { notifyAdmin(it) }
    }

    /** Periodic server-thread sweep: expired offers go back to online owners; offline owners get theirs when they connect. */
    @Synchronized
    fun sweepExpired(server: MinecraftServer) {
        val current = context ?: return
        val returned = try {
            current.engine.returnExpired({ eligibleForReturn(server.playerList.getPlayer(it) != null, current.reconciler.isPending(it)) }, 3)
        } catch (error: Exception) {
            ZianGts.LOGGER.error("Zian GTS V2 expired-offer return failed", error)
            emptyList()
        }
        returned.forEach { offer ->
            server.playerList.getPlayer(offer.owner.playerId)?.sendSystemMessage(com.zianblk.ziangts.Messages.format(
                Component.translatable("ziangts.net.expired_returned", offer.pokemon.species.substringAfter(':'))))
        }
        checkQuarantine(server)
    }

    /** Admin view of the open reconciliation entries (oldest first) and how many there are. */
    fun reconcileOpen(limit: Int): Pair<List<com.zianblk.ziangts.v2.port.ReconcileEntry>, Int>? =
        ledger?.let { it.allOpen(limit) to it.openCount() }

    fun reconcileCloseManual(seq: Long): Boolean = ledger?.closeManual(seq) ?: false

    /** ServerStoppedEvent: Cobblemon has finished saving, so only now the session may be marked as cleanly stopped. */
    @Synchronized
    fun serverStopped() {
        val opened = ledger ?: return
        ledger = null
        closeLedgerCleanly(opened)?.let { ZianGts.LOGGER.error("Zian GTS reconciliation log close failed", it) }
    }

    internal fun closeLedgerCleanly(opened: com.zianblk.ziangts.v2.persistence.DurableReconciliationLedger): Exception? =
        try { opened.cleanStop(); opened.close(); null } catch (error: Exception) { error }

    /** Player connected: check their real store against the entries of a crashed session, before they can act. */
    fun reconcileLogin(player: net.minecraft.server.level.ServerPlayer) {
        context?.reconciler?.enqueue(player.uuid)
    }

    /** Every tick: at most [RECONCILE_PER_TICK] queued players are checked, so a connection storm cannot spike the tick. */
    fun reconcileTick(server: MinecraftServer) {
        val current = context ?: return
        try {
            current.reconciler.processQueue(RECONCILE_PER_TICK) { server.playerList.getPlayer(it) != null }
            if (server.tickCount % 20 == 0) current.reconciler.sweepOld()
        }
        catch (error: Exception) { ZianGts.LOGGER.error("[ZIAN-AUDIT] reconciliation tick failed", error) }
    }

    /** The expired-offer sweep skips players whose reconciliation is still queued. */
    internal fun eligibleForReturn(online: Boolean, reconciling: Boolean): Boolean = online && !reconciling

    internal fun windowFor(saveIntervalSeconds: Int?): Long = maxOf(60_000L, 2_000L * (saveIntervalSeconds ?: 30))

    private fun saveWindowMs(): Long =
        windowFor(try { com.cobblemon.mod.common.Cobblemon.config.pokemonSaveIntervalSeconds } catch (_: Throwable) { null })

    /** The market tells this player "checking..." until their reconciliation ran. */
    fun isReconciling(playerId: java.util.UUID): Boolean = context?.reconciler?.isPending(playerId) == true

    private fun onReconciled(server: MinecraftServer, outcome: com.zianblk.ziangts.v2.application.Reconciler.Outcome) {
        val target = server.playerList.getPlayer(outcome.player)
        val species = outcome.species?.substringAfter(':') ?: ""
        val mine = when (outcome.action) {
            com.zianblk.ziangts.v2.application.Reconciler.Action.DUPLICATE_REMOVED -> Component.translatable("ziangts.reconcile.duplicate_removed")
            com.zianblk.ziangts.v2.application.Reconciler.Action.REDELIVERED -> Component.translatable("ziangts.reconcile.restored", species)
            com.zianblk.ziangts.v2.application.Reconciler.Action.REDELIVERY_PENDING -> Component.translatable("ziangts.reconcile.pending", species)
        }
        target?.sendSystemMessage(com.zianblk.ziangts.Messages.format(mine.withStyle(ChatFormatting.YELLOW)))
        val audit = Component.translatable("ziangts.reconcile.audit", outcome.action.name, target?.scoreboardName ?: outcome.player.toString(), outcome.pokemon.toString()).withStyle(ChatFormatting.RED)
        server.playerList.players.filter { GtsPermissions.allows(it, "admin.recovery", it.hasPermissions(2)) }
            .forEach { it.sendSystemMessage(com.zianblk.ziangts.Messages.format(audit)) }
    }

    /** Called when a player joins: admins who connect after the block also get the alert. */
    fun notifyAdmin(player: net.minecraft.server.level.ServerPlayer) {
        val journal = blockedJournal ?: return
        if (!GtsPermissions.allows(player, "admin.recovery", player.hasPermissions(2))) return
        player.sendSystemMessage(com.zianblk.ziangts.Messages.format(
            Component.translatable("ziangts.alert.blocked", journal.unresolved().size).withStyle(ChatFormatting.RED)))
    }

    internal fun shouldBlock(hasContext: Boolean, blocksTrading: Boolean): Boolean = hasContext && blocksTrading

    /** Copies the in-transit Pokemon/price recorded in the WAL to readable files; failures only log. */
    internal fun dumpWalEvidence(dir: java.nio.file.Path, journal: DurableTradeJournal) {
        val store = com.zianblk.ziangts.v2.persistence.FileRecoveryStore(dir)
        journal.unresolved().forEach { pending ->
            val payload = pending.payload ?: return@forEach
            try { store.dumpEvidence(pending.ticket.operationId, payload) }
            catch (error: Exception) { ZianGts.LOGGER.error("Could not write WAL evidence for {}", pending.ticket.operationId, error) }
        }
    }

    internal fun mayStart(hasContext: Boolean, hasBlockedJournal: Boolean): Boolean =
        !hasContext && !hasBlockedJournal

    internal fun closeRuntimeResources(history: AutoCloseable, journal: AutoCloseable): Exception? {
        var failure: Exception? = null
        try {
            history.close()
        } catch (error: Exception) {
            failure = error
        }
        try {
            journal.close()
        } catch (error: Exception) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
        return failure
    }

    fun settingsPath(): java.nio.file.Path = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("ziangts/market.json")
    fun settings(): GtsSettings? = currentSettings

    private fun apply(new: GtsSettings) {
        context?.engine?.updateLimits(new.maxOffersPerPlayer, new.maxTotalOffers, new.minPrice, new.maxPrice, new.offerLifetime)
        currentSettings = new
    }

    /** Re-reads market.json. On any error nothing changes and the readable reason is returned. */
    @Synchronized
    fun reloadSettings(actor: String): Result<GtsSettings> = runCatching {
        val before = currentSettings
        GtsSettings.load(settingsPath()).also { apply(it); if (before != null) audit(actor, before, it) }
    }

    private fun audit(actor: String, before: GtsSettings, after: GtsSettings) =
        ZianGts.LOGGER.info("[ZIAN-AUDIT] action=gts_settings_change player={} antes={} despues={}", actor, before, after)

    /** Editor save: backup, atomic write, hot apply, audit. Validation of the values is the caller's job (MarketEditorChecks). */
    @Synchronized
    fun saveSettings(actor: String, new: GtsSettings): Result<GtsSettings> = runCatching {
        MarketEditorChecks.saveWithBackup(settingsPath(), new).also { apply(new); audit(actor, it, new) }
        new
    }

    @Synchronized
    fun undoSettings(actor: String): Result<GtsSettings> = runCatching {
        val (before, restored) = MarketEditorChecks.undo(settingsPath())
        apply(restored); audit(actor, before, restored)
        restored
    }

    fun engineOrNull(): TradeEngine? = context?.engine
    fun partyPokemonId(playerId: java.util.UUID, slot: Int): java.util.UUID? =
        context?.pokemon?.partyPokemonId(playerId, slot)

    fun partyEntries(playerId: java.util.UUID): List<CobblemonPokemonPort.PartyEntry>? =
        context?.pokemon?.partyEntries(playerId)



    /**
     * Read-only market projection for commands/network/UI.
     * Returning null instead of opening storage separately preserves the single runtime owner.
     */
    fun marketView(query: MarketQuery): MarketView? = context?.market?.query(query)

    /**
     * Final UI-facing market projection. The runtime owns visibility and action eligibility;
     * clients only render the returned model.
     */
    fun marketScreen(request: MarketScreenRequest): MarketScreenModel? =
        context?.market?.screen(request)

    /** Completed trades involving this player, newest first. */
    fun historyFor(playerId: java.util.UUID, limit: Int = 50): List<TradeHistoryRecord>? {
        require(limit in 1..500) { "history limit must be between 1 and 500" }
        val history = context?.history ?: return null
        return history.forPlayer(playerId, limit)
    }

    /** One history page (offset 0 = newest) plus the player's total, or null while the runtime is closed. */
    fun historyPage(playerId: java.util.UUID, offset: Int, limit: Int): Pair<List<TradeHistoryRecord>, Int>? {
        require(limit in 1..50 && offset >= 0) { "invalid history page" }
        val history = context?.history ?: return null
        return history.forPlayerPage(playerId, offset, limit) to history.countForPlayer(playerId)
    }

    /** Read-only pending seller proceeds for UI/commands. */
    fun proceedsFor(playerId: java.util.UUID): Map<ProceedsKey, Long>? =
        context?.market?.balances(playerId)
    fun reference(id:java.util.UUID):String=(context?.journal ?: blockedJournal)?.reference(id) ?: "GTS-NO-DISPONIBLE"
    fun referenceOwner(id:java.util.UUID):String=(context?.journal ?: blockedJournal)?.referenceOwner(id) ?: "Desconocido"
    fun resolveReference(value:String):java.util.UUID=(context?.journal ?: blockedJournal)?.resolveReference(value) ?: java.util.UUID.fromString(value)
    fun unresolvedTransactions(): List<DurableTradeJournal.Pending> =
        (context?.journal ?: blockedJournal)?.unresolved() ?: emptyList()

    @Synchronized
    fun resolveBlockedTransaction(operationId: java.util.UUID, note: String): Boolean {
        check(ownerServer?.isSameThread == true) { "Recovery resolution requires the server thread" }
        check(context == null) { "recovery resolution is only allowed while V2 trading is blocked" }
        val journal = blockedJournal ?: return false
        if (journal.unresolved().none { it.ticket.operationId == operationId }) return false
        journal.resolve(operationId, note)
        blockedReason = if (journal.blocksTrading()) "unresolved transaction journal"
        else "recovery resolved; restart server to reopen V2 trading"
        return true
    }

    fun isReady(): Boolean = context != null
    fun blockedReason(): String? = blockedReason
}
