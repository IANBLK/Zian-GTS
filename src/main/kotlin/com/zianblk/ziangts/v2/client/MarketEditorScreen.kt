package com.zianblk.ziangts.v2.client

import com.zianblk.ziangts.v2.network.OpenMarketEditorPayload
import com.zianblk.ziangts.v2.network.SaveMarketSettingsPayload
import com.zianblk.ziangts.v2.runtime.GtsSettings
import com.zianblk.ziangts.v2.runtime.MarketEditorChecks
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.network.PacketDistributor
import java.text.NumberFormat

/** OP editor for market.json. The server re-checks permission and ranges; this screen only validates live. */
class MarketEditorScreen(private val initial: OpenMarketEditorPayload) : ResponsiveScreen(Component.translatable("ziangts.editor.title")) {
    private class Field(val key: String, val errorKey: String, val default: Long)

    private val d = GtsSettings()
    private val fields = listOf(
        Field("per_player", MarketEditorChecks.ERR_PER_PLAYER, d.maxOffersPerPlayer.toLong()),
        Field("lifetime", MarketEditorChecks.ERR_LIFETIME, d.offerLifetimeHours),
        Field("min_price", MarketEditorChecks.ERR_MIN_PRICE, d.minPrice),
        Field("max_price", MarketEditorChecks.ERR_MAX_PRICE, d.maxPrice),
        Field("total", MarketEditorChecks.ERR_TOTAL, d.maxTotalOffers.toLong())
    )
    private val texts = mutableListOf(
        initial.maxOffersPerPlayer.toString(), initial.offerLifetimeHours.toString(), initial.minPrice.toString(),
        initial.maxPrice.toString(), initial.maxTotalOffers.toString()
    )
    private val boxes = ArrayList<EditBox>()
    private var saveButton: Button? = null
    private var armed = false
    private var pending = false
    private var resultOk = false
    private var result: Component? = null
    private var errors: List<String?> = List(5) { null }

    private val rowTop get() = (height - PANEL_H) / 2 + 40
    private val left get() = (width - PANEL_W) / 2

    override fun init() {
        fitViewport(PANEL_W + 40, minHeightFor(PANEL_H, minecraft!!.window.guiScaledHeight))
        boxes.clear()
        fields.forEachIndexed { i, f ->
            val box = EditBox(font, left + 250, rowTop + i * ROW, 172, 20, Component.translatable("ziangts.editor.field.${f.key}"))
            box.setFilter { t -> t.all(Char::isDigit) && t.length <= 19 }
            box.value = texts[i]
            box.setResponder { v -> texts[i] = v; armed = false; refresh() }
            boxes.add(addRenderableWidget(box))
        }
        val y = (height - PANEL_H) / 2 + PANEL_H - 34
        saveButton = addRenderableWidget(GtsButton.create(Component.translatable("ziangts.editor.save")) { save() }.bounds(left + 18, y, 128, 22).build())
        addRenderableWidget(GtsButton.create(Component.translatable("ziangts.editor.defaults")) {
            fields.forEachIndexed { i, f -> boxes[i].value = f.default.toString() }
        }.bounds(left + 156, y, 128, 22).build())
        addRenderableWidget(GtsButton.create(Component.translatable("ziangts.editor.cancel")) { onClose() }.bounds(left + 294, y, 128, 22).build())
        refresh()
    }

    private fun refresh() {
        val parsed = texts.map { it.toLongOrNull() }
        val keys = MarketEditorChecks.check(
            parsed[0] ?: fields[0].default, parsed[1] ?: fields[1].default, parsed[2] ?: fields[2].default,
            parsed[3] ?: fields[3].default, parsed[4] ?: fields[4].default
        )
        /* An unparsable box (empty or over Long) is always its own error, whatever the others say. */
        errors = fields.mapIndexed { i, f -> if (parsed[i] == null) "ziangts.editor.err.number" else if (f.errorKey in keys) f.errorKey else null }
        saveButton?.active = !pending && errors.all { it == null }
        saveButton?.message = Component.translatable(if (armed) "ziangts.editor.confirm" else "ziangts.editor.save")
    }

    private fun save() {
        if (errors.any { it != null } || pending) return
        if (!armed) { armed = true; result = null; refresh(); return }
        val v = texts.map { it.toLong() }
        pending = true
        refresh()
        PacketDistributor.sendToServer(SaveMarketSettingsPayload(v[0], v[1], v[2], v[3], v[4]))
    }

    fun showResult(ok: Boolean, message: Component) {
        pending = false; armed = false; resultOk = ok; result = message
        refresh()
    }

    override fun renderCanvas(g: GuiGraphics, mx: Int, my: Int, partial: Float) {
        ZianGtsTheme.background(g, width, height)
        val x = left; val y = (height - PANEL_H) / 2
        g.fill(x, y, x + PANEL_W, y + PANEL_H, 0xF0181D24.toInt())
        g.fill(x, y, x + PANEL_W, y + 3, ZianGtsTheme.GOLD)
        g.drawCenteredString(font, title, width / 2, y + 14, ZianGtsTheme.GOLD)
        val number = NumberFormat.getIntegerInstance()
        fields.forEachIndexed { i, f ->
            val top = rowTop + i * ROW
            val bad = errors[i] != null
            g.drawString(font, Component.translatable("ziangts.editor.field.${f.key}"), x + 18, top + 6, if (bad) 0xFFFF6B6B.toInt() else ZianGtsTheme.TEXT)
            if (bad) {
                boxes[i].setTextColor(0xFFFF6B6B.toInt())
                g.renderOutline(boxes[i].x - 1, boxes[i].y - 1, boxes[i].width + 2, boxes[i].height + 2, 0xFFFF6B6B.toInt())
                g.drawString(font, font.plainSubstrByWidth(Component.translatable(errors[i]!!).string, PANEL_W - 36), x + 18, top + 23, 0xFFFF6B6B.toInt())
            } else {
                boxes[i].setTextColor(0xFFE0E0E0.toInt())
                val n = texts[i].toLongOrNull()
                if (n != null && n >= 1000) g.drawString(font, number.format(n), x + 18, top + 23, ZianGtsTheme.TEXT_DISABLED)
            }
            // ayuda solo sobre la etiqueta: sobre el campo taparía lo que se escribe y el error
            if (mx in x + 18 until boxes[i].x - 4 && my in top..top + 20) {
                queueTooltip(listOf(
                    Component.translatable("ziangts.editor.field.${f.key}").withStyle(ChatFormatting.GOLD),
                    Component.translatable("ziangts.editor.help.${f.key}", number.format(f.default)).withStyle(ChatFormatting.GRAY)
                ))
            }
        }
        result?.let {
            val lines = font.split(it, PANEL_W - 36).take(2)
            lines.forEachIndexed { n, line -> g.drawCenteredString(font, line, width / 2, y + PANEL_H - 52 - (lines.size - 1 - n) * 10, if (resultOk) 0xFF7CFC9A.toInt() else 0xFFFF6B6B.toInt()) }
        } ?: if (armed) g.drawCenteredString(font, Component.translatable("ziangts.editor.confirm_hint"), width / 2, y + PANEL_H - 52, ZianGtsTheme.GOLD) else Unit
        renderWidgets(g, mx, my, partial)
    }

    override fun isPauseScreen() = false

    private companion object {
        const val PANEL_W = 440
        const val PANEL_H = 300
        const val ROW = 38
    }
}
