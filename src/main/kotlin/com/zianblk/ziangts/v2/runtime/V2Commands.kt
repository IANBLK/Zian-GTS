package com.zianblk.ziangts.v2.runtime

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.network.PacketDistributor
import com.zianblk.ziangts.v2.network.OpenMarketScreenPayload
import com.zianblk.ziangts.v2.network.OpenMarketEditorPayload

/**
 * Production-facing V2 commands.
 *
 * Player access is intentionally limited to opening the native market UI.
 * Recovery/status use server-side administrative permissions; without LuckPerms
 * the default remains operator level 2.
 */
object V2Commands {
    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        val root = Commands.literal("ZianGTS").requires { GtsPermissions.allows(it,"use") }
            .executes { ctx -> open(ctx.source) }
            .then(Commands.literal("open").requires { GtsPermissions.allows(it,"use") }.executes { ctx -> open(ctx.source) })
            .then(Commands.literal("status")
                .requires { GtsPermissions.allows(it, "admin.recovery", defaultAdmin = true) }
                .executes { ctx ->
                    val ready = ZianGtsV2Runtime.isReady()
                    val detail = ZianGtsV2Runtime.blockedReason() ?: "ready"
                    ctx.source.sendSuccess(
                        { Component.translatableWithFallback("ziangts.cmd.status", "Zian GTS V2: ready=%s, status=%s", ready.toString(), detail) },
                        false
                    )
                    1
                })
            .then(Commands.literal("recovery")
                .requires { GtsPermissions.allows(it, "admin.recovery", defaultAdmin = true) }
                .executes { ctx ->
                    val pending = ZianGtsV2Runtime.unresolvedTransactions()
                    if (pending.isEmpty()) {
                        ctx.source.sendSuccess(
                            { Component.translatableWithFallback("ziangts.cmd.recovery.none", "Zian GTS: no hay operaciones pendientes de revisión.") },
                            false
                        )
                    } else {
                        ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.recovery.pending", "Zian GTS: %s operaciones requieren revisión; el mercado permanece bloqueado.", pending.size))
                        pending.take(10).forEach { incident ->
                            ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.recovery.incident", "%s · jugador=%s · operación=%s fase=%s enRevisión=%s motivo=%s", ZianGtsV2Runtime.reference(incident.ticket.operationId).toString(), ZianGtsV2Runtime.referenceOwner(incident.ticket.operationId).toString(), incident.ticket.operation.toString(), incident.stage.toString(), incident.quarantined.toString(), incident.reason ?: "-"))
                        }
                    }
                    1
                }
                .then(Commands.literal("resolve")
                    .requires { GtsPermissions.allows(it, "admin.recovery.resolve", defaultAdmin = true) }
                    .then(Commands.argument("operation", StringArgumentType.word()).requires { GtsPermissions.allows(it, "admin.recovery.resolve", defaultAdmin = true) }.suggests { _,b -> net.minecraft.commands.SharedSuggestionProvider.suggest(ZianGtsV2Runtime.unresolvedTransactions().map{ZianGtsV2Runtime.reference(it.ticket.operationId)},b) }
                        .executes { ctx ->
                            val idText = StringArgumentType.getString(ctx, "operation")
                            val id = parseReference(ctx.source, idText) ?: return@executes 0
                            ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.recovery.check", "Comprueba el cobro, el almacenamiento Pokémon y el GTS. No se compensa nada automáticamente. Para confirmar: /ZianGTS recovery resolve %s confirm", idText))
                            1
                        }
                        .then(Commands.literal("confirm").requires { GtsPermissions.allows(it, "admin.recovery.resolve", defaultAdmin = true) }.executes { ctx ->
                            val idText = StringArgumentType.getString(ctx, "operation")
                            val id = parseReference(ctx.source, idText) ?: return@executes 0
                            val actor = ctx.source.entity?.uuid?.toString() ?: "console"
                            val resolved = try {
                                ZianGtsV2Runtime.resolveBlockedTransaction(
                                    id,
                                    "manual reconciliation confirmed by $actor"
                                )
                            } catch (error: Exception) {
                                ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.recovery.failed", "No se pudo registrar la revisión: %s", (error.message ?: error.javaClass.simpleName)))
                                return@executes 0
                            }
                            if (!resolved) {
                                ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.recovery.not_found", "No existe una operación pendiente con esa referencia."))
                                0
                            } else {
                                ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.recovery.resolved", "Revisión de %s registrada tras la conciliación manual. Reinicia el servidor antes de reabrir el mercado.", idText) }, true)
                                1
                            }
                        }))))
        val adminReconcile = { source: CommandSourceStack -> GtsPermissions.allows(source, "admin.recovery.resolve", defaultAdmin = true) }
        root.then(Commands.literal("reconcile")
            .requires(adminReconcile)
            .executes { ctx ->
                val view = ZianGtsV2Runtime.reconcileOpen(10)
                if (view == null || view.second == 0) {
                    ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.reconcile.none", "Zian GTS: no hay entradas de reconciliación abiertas.") }, false)
                } else {
                    val number = java.text.NumberFormat.getIntegerInstance()
                    ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.reconcile.header", "Zian GTS: %s entradas de reconciliación abiertas (se muestran las más antiguas).", number.format(view.second)) }, false)
                    val now = System.currentTimeMillis()
                    view.first.forEach { e ->
                        ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.reconcile.entry", "#%s · jugador=%s · Pokémon=%s · tipo=%s · antigüedad=%s días",
                            e.seq.toString(), e.player.toString(), e.pokemon.toString(), e.kind.name, number.format(maxOf(0L, (now - e.at) / 86_400_000L))) }, false)
                    }
                }
                1
            }
            .then(Commands.literal("close")
                .requires(adminReconcile)
                .then(Commands.argument("seq", com.mojang.brigadier.arguments.LongArgumentType.longArg(1))
                    .requires(adminReconcile)
                    .executes { ctx ->
                        val seq = com.mojang.brigadier.arguments.LongArgumentType.getLong(ctx, "seq")
                        if (ZianGtsV2Runtime.reconcileCloseManual(seq)) {
                            ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.reconcile.closed", "Entrada %s cerrada a mano.", seq.toString()) }, true)
                            1
                        } else {
                            ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.reconcile.not_found", "No existe una entrada abierta con ese número."))
                            0
                        }
                    })))
        val adminReload = { source: CommandSourceStack -> GtsPermissions.allows(source, "admin.reload", defaultAdmin = true) }
        val adminEditor = { source: CommandSourceStack -> GtsPermissions.allows(source, "admin.editor", defaultAdmin = true) }
        root.then(Commands.literal("admin").requires { adminReload(it) || adminEditor(it) }
            .then(Commands.literal("reload").requires(adminReload).executes { ctx ->
                ZianGtsV2Runtime.reloadSettings(ctx.source.entity?.uuid?.toString() ?: "console").fold(
                    {
                        ctx.source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.reload.ok", "Zian GTS: configuración recargada (máx. por jugador %s, caducidad %s h, total %s).", java.text.NumberFormat.getIntegerInstance().format(it.maxOffersPerPlayer), java.text.NumberFormat.getIntegerInstance().format(it.offerLifetimeHours), java.text.NumberFormat.getIntegerInstance().format(it.maxTotalOffers)) }, true)
                        1
                    },
                    {
                        ctx.source.sendFailure(Component.translatableWithFallback("ziangts.cmd.reload.failed", "Zian GTS: no se recargó nada, market.json no es válido: %s. Corrígelo o bórralo para volver a los valores por defecto.", (it.message ?: it.javaClass.simpleName)))
                        0
                    }
                )
            })
            .then(Commands.literal("editor").requires(adminEditor)
                .executes { ctx -> openEditor(ctx.source) }
                .then(Commands.literal("deshacer").requires(adminEditor).executes { ctx -> undoEditor(ctx.source) })))
        val registered=dispatcher.register(root)
        if(dispatcher.root.getChild("gts")==null)dispatcher.register(Commands.literal("gts").requires { GtsPermissions.allows(it,"use") }.executes { open(it.source) }.redirect(registered))
    }

    private fun openEditor(source: CommandSourceStack): Int {
        val player = try { source.playerOrException } catch (_: Exception) {
            source.sendFailure(Component.translatableWithFallback("ziangts.cmd.player_only", "This command must be used by a player."))
            return 0
        }
        val current = ZianGtsV2Runtime.settings() ?: try { GtsSettings.load(ZianGtsV2Runtime.settingsPath()) } catch (error: Exception) {
            source.sendFailure(Component.translatableWithFallback("ziangts.cmd.reload.failed", "Zian GTS: no se recargó nada, market.json no es válido: %s. Corrígelo o bórralo para volver a los valores por defecto.", (error.message ?: error.javaClass.simpleName)))
            return 0
        }
        PacketDistributor.sendToPlayer(player, OpenMarketEditorPayload(current.maxOffersPerPlayer.toLong(), current.offerLifetimeHours, current.minPrice, current.maxPrice, current.maxTotalOffers.toLong()))
        return 1
    }

    private fun undoEditor(source: CommandSourceStack): Int {
        val actor = source.entity?.uuid?.toString() ?: "console"
        return ZianGtsV2Runtime.undoSettings(actor).fold(
            {
                source.sendSuccess({ Component.translatableWithFallback("ziangts.cmd.editor.undone", "Zian GTS: restaurada la copia anterior de la configuración y aplicada en caliente.") }, true)
                1
            },
            {
                source.sendFailure(Component.translatableWithFallback("ziangts.cmd.editor.undo_failed", "Zian GTS: no se pudo deshacer (no hay copia válida): %s", (it.message ?: it.javaClass.simpleName)))
                0
            }
        )
    }

    private fun parseReference(source:CommandSourceStack,value:String):java.util.UUID?=try{ZianGtsV2Runtime.resolveReference(value)}catch(error:Exception){source.sendFailure(Component.translatableWithFallback("ziangts.cmd.bad_reference", "Referencia inexistente. Usa el autocompletado o un UUID válido."));null}
    private fun open(source: CommandSourceStack): Int {
        val player = try {
            source.playerOrException
        } catch (_: Exception) {
            source.sendFailure(Component.translatableWithFallback("ziangts.cmd.player_only", "This command must be used by a player."))
            return 0
        }
        if (!GtsPermissions.allows(player, "use")) {
            source.sendFailure(GtsPermissions.denialMessage())
            return 0
        }
        if (!ZianGtsV2Runtime.isReady()) {
            source.sendFailure(Component.translatableWithFallback("ziangts.cmd.market_unavailable", "Zian GTS V2 market unavailable: %s", ZianGtsV2Runtime.blockedReason().toString()))
            return 0
        }
        if (ZianGtsV2Runtime.isReconciling(player.uuid)) {
            source.sendFailure(Component.translatableWithFallback("ziangts.net.checking", "Comprobando tu almacenamiento tras la reconexión… inténtalo de nuevo en unos segundos."))
            return 0
        }
        PacketDistributor.sendToPlayer(player, OpenMarketScreenPayload)
        return 1
    }

    private fun parseUuid(source: CommandSourceStack, value: String): java.util.UUID? =
        try {
            java.util.UUID.fromString(value)
        } catch (_: IllegalArgumentException) {
            source.sendFailure(Component.translatableWithFallback("ziangts.cmd.invalid_uuid", "Invalid operation UUID: %s", value))
            null
        }
}
