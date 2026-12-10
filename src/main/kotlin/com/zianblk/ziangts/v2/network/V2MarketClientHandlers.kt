package com.zianblk.ziangts.v2.network

import com.zianblk.ziangts.v2.client.V2MarketClientScreens

/**
 * Client-only packet actions kept out of the common network registration class.
 */
object V2MarketClientHandlers {
    fun openMarketScreen() {
        V2MarketClientScreens.openMarket()
    }

    fun openEditor(payload: OpenMarketEditorPayload) = V2MarketClientScreens.openEditor(payload)

    fun editorResult(payload: MarketSettingsResultPayload) = V2MarketClientScreens.editorResult(payload)
}
