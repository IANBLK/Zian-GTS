package com.zianblk.ziangts

import com.zianblk.ziangts.v2.runtime.ZianGtsV2Runtime
import com.zianblk.ziangts.v2.runtime.V2Commands
import com.zianblk.ziangts.v2.runtime.YouerPermissionBridge
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.server.ServerStoppedEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import org.slf4j.LoggerFactory

@Mod(ZianGts.MOD_ID)
class ZianGts(container: ModContainer, bus: net.neoforged.bus.api.IEventBus) {
    init {
        bus.addListener(com.zianblk.ziangts.v2.network.V2MarketNetwork::register)
        NeoForge.EVENT_BUS.addListener { event: RegisterCommandsEvent ->
            V2Commands.register(event.dispatcher)
        }
        NeoForge.EVENT_BUS.addListener { event: ServerStartedEvent ->
            YouerPermissionBridge.registerPlayerAccess()
            ZianGtsV2Runtime.start(event.server)
        }
        NeoForge.EVENT_BUS.addListener { event: net.neoforged.neoforge.event.tick.ServerTickEvent.Post ->
            ZianGtsV2Runtime.reconcileTick(event.server)
            if (event.server.tickCount % SWEEP_TICKS == 0) ZianGtsV2Runtime.sweepExpired(event.server)
        }
        NeoForge.EVENT_BUS.addListener { event: net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent ->
            (event.entity as? net.minecraft.server.level.ServerPlayer)?.let { ZianGtsV2Runtime.reconcileLogin(it); ZianGtsV2Runtime.notifyAdmin(it) }
        }
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST) { _: ServerStoppedEvent -> ZianGtsV2Runtime.serverStopped() }
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST) { event: ServerStoppingEvent ->
            ZianGtsV2Runtime.stop(event.server)
        }
        LOGGER.info("Inicializando Zian GTS")
    }

    companion object {
        const val MOD_ID = "ziangts"
        private const val SWEEP_TICKS = 600
        val LOGGER = LoggerFactory.getLogger("Zian GTS")
    }
}
