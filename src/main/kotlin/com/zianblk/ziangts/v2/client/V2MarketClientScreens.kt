package com.zianblk.ziangts.v2.client

import com.zianblk.ziangts.v2.network.MarketSettingsResultPayload
import com.zianblk.ziangts.v2.network.OpenMarketEditorPayload
import net.minecraft.client.Minecraft

/**
 * Client-only bridge for V2 screen operations.
 *
 * Network registration must invoke this bridge only on the physical client.
 * Keeping Minecraft client classes here prevents the server-side runtime and
 * business layers from acquiring client dependencies.
 */
object V2MarketClientScreens {
    fun openMarket() {
        val minecraft = Minecraft.getInstance()
        minecraft.execute {
            minecraft.setScreen(MarketScreen())
        }
    }

    fun openEditor(payload: OpenMarketEditorPayload) {
        val minecraft = Minecraft.getInstance()
        minecraft.execute { minecraft.setScreen(MarketEditorScreen(payload)) }
    }

    fun editorResult(payload: MarketSettingsResultPayload) {
        val minecraft = Minecraft.getInstance()
        minecraft.execute { (minecraft.screen as? MarketEditorScreen)?.showResult(payload.success, payload.message) }
    }
}
