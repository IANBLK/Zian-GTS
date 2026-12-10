package com.zianblk.ziangts.v2.network

import com.zianblk.ziangts.v2.domain.MarketTab
import com.zianblk.ziangts.v2.domain.OfferFilter
import com.zianblk.ziangts.v2.domain.OfferSort
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.codec.StreamCodec
import java.util.UUID

/**
 * Explicit codecs for the V2 market protocol.
 *
 * Kept separate from payload registration so NeoForge API wiring can change without
 * changing the transport contract or its tests.
 */
object MarketPayloadCodecs {
    val PAGE_REQUEST: StreamCodec<RegistryFriendlyByteBuf, MarketPageRequest> =
        StreamCodec.of(
            { buf, value -> encodeRequest(buf, value) },
            { buf -> decodeRequest(buf) }
        )

    val PAGE_RESPONSE: StreamCodec<RegistryFriendlyByteBuf, MarketPageResponse> =
        StreamCodec.of(
            { buf, value -> encodeResponse(buf, value) },
            { buf -> decodeResponse(buf) }
        )

    val REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, MarketPageRequestPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeVarLong(value.requestId); PAGE_REQUEST.encode(buf, value.request) },
            { buf -> MarketPageRequestPayload(buf.readVarLong(), PAGE_REQUEST.decode(buf)) }
        )

    val RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, MarketPageResponsePayload> =
        StreamCodec.of(
            { buf, value -> buf.writeVarLong(value.requestId); PAGE_RESPONSE.encode(buf, value.response) },
            { buf -> MarketPageResponsePayload(buf.readVarLong(), PAGE_RESPONSE.decode(buf)) }
        )

    val OPEN_SCREEN_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, OpenMarketScreenPayload> =
        StreamCodec.of(
            { _, _ -> },
            { _ -> OpenMarketScreenPayload }
        )

    val ACTION_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, MarketActionRequestPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeUUID(value.offerId); buf.writeEnum(value.action) },
            { buf -> MarketActionRequestPayload(buf.readUUID(), buf.readEnum(MarketAction::class.java)) }
        )

    val ACTION_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, MarketActionResponsePayload> =
        StreamCodec.of(
            { buf, value -> buf.writeUUID(value.offerId); buf.writeBoolean(value.success); ComponentSerialization.STREAM_CODEC.encode(buf, value.message) },
            { buf -> MarketActionResponsePayload(buf.readUUID(), buf.readBoolean(), ComponentSerialization.STREAM_CODEC.decode(buf)) }
        )

    val PUBLISH_OPTIONS_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, PublishOptionsRequestPayload> =
        StreamCodec.of({ _, _ -> }, { _ -> PublishOptionsRequestPayload })

    val PUBLISH_OPTIONS_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, PublishOptionsResponsePayload> =
        StreamCodec.of(
            { buf, value ->
                buf.writeVarInt(value.response.party.size)
                value.response.party.forEach {
                    buf.writeVarInt(it.slot); buf.writeUUID(it.pokemonId); buf.writeUtf(it.species, 128)
                    buf.writeVarInt(it.level); buf.writeBoolean(it.shiny); buf.writeBoolean(it.alpha); buf.writeBoolean(it.legendary)
                }
                buf.writeVarInt(value.response.currencies.size)
                value.response.currencies.forEach { buf.writeUtf(it, 128) }
            },
            { buf ->
                val partyCount = buf.readVarInt().also { require(it in 0..6) }
                val party = List(partyCount) {
                    PartyEntryDto(buf.readVarInt(), buf.readUUID(), buf.readUtf(128), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean())
                }
                val currencyCount = buf.readVarInt().also { require(it in 0..64) }
                PublishOptionsResponsePayload(PublishOptionsResponse(party, List(currencyCount) { buf.readUtf(128) }))
            }
        )

    val PUBLISH_OFFER_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, PublishOfferRequestPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeUUID(value.pokemonId); buf.writeVarLong(value.amount); buf.writeUtf(value.currency, 128) },
            { buf -> PublishOfferRequestPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(128)) }
        )

    val PUBLISH_OFFER_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, PublishOfferResponsePayload> =
        StreamCodec.of(
            { buf, value -> buf.writeBoolean(value.success); ComponentSerialization.STREAM_CODEC.encode(buf, value.message) },
            { buf -> PublishOfferResponsePayload(buf.readBoolean(), ComponentSerialization.STREAM_CODEC.decode(buf)) }
        )

    val OPEN_EDITOR_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, OpenMarketEditorPayload> =
        StreamCodec.of(
            { buf, v -> writeSettings(buf, v.maxOffersPerPlayer, v.offerLifetimeHours, v.minPrice, v.maxPrice, v.maxTotalOffers) },
            { buf -> OpenMarketEditorPayload(buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong()) }
        )

    val SAVE_SETTINGS_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, SaveMarketSettingsPayload> =
        StreamCodec.of(
            { buf, v -> writeSettings(buf, v.maxOffersPerPlayer, v.offerLifetimeHours, v.minPrice, v.maxPrice, v.maxTotalOffers) },
            { buf -> SaveMarketSettingsPayload(buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong()) }
        )

    val SETTINGS_RESULT_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, MarketSettingsResultPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeBoolean(value.success); ComponentSerialization.STREAM_CODEC.encode(buf, value.message) },
            { buf -> MarketSettingsResultPayload(buf.readBoolean(), ComponentSerialization.STREAM_CODEC.decode(buf)) }
        )

    private fun writeSettings(buf: RegistryFriendlyByteBuf, vararg values: Long) = values.forEach { buf.writeVarLong(it) }

    val PROCEEDS_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, ProceedsRequestPayload> =
        StreamCodec.of({ _, _ -> }, { _ -> ProceedsRequestPayload })

    val PROCEEDS_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, ProceedsResponsePayload> =
        StreamCodec.of(
            { buf, value ->
                buf.writeVarInt(value.entries.size)
                value.entries.forEach { buf.writeUtf(it.adapter, 128); buf.writeUtf(it.currency, 128); buf.writeVarLong(it.amount) }
            },
            { buf ->
                val count = buf.readVarInt().also { require(it in 0..64) }
                ProceedsResponsePayload(List(count) { ProceedsEntryDto(buf.readUtf(128), buf.readUtf(128), buf.readVarLong()) })
            }
        )

    val CLAIM_PROCEEDS_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, ClaimProceedsRequestPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeUtf(value.adapter, 128); buf.writeUtf(value.currency, 128) },
            { buf -> ClaimProceedsRequestPayload(buf.readUtf(128), buf.readUtf(128)) }
        )

    val CLAIM_PROCEEDS_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, ClaimProceedsResponsePayload> =
        StreamCodec.of(
            { buf, value -> buf.writeBoolean(value.success); ComponentSerialization.STREAM_CODEC.encode(buf, value.message) },
            { buf -> ClaimProceedsResponsePayload(buf.readBoolean(), ComponentSerialization.STREAM_CODEC.decode(buf)) }
        )

    val HISTORY_REQUEST_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, HistoryRequestPayload> =
        StreamCodec.of(
            { buf, value -> buf.writeVarInt(value.page); buf.writeVarInt(value.pageSize) },
            { buf -> HistoryRequestPayload(buf.readVarInt(), buf.readVarInt()) }
        )

    val HISTORY_RESPONSE_PAYLOAD: StreamCodec<RegistryFriendlyByteBuf, HistoryResponsePayload> =
        StreamCodec.of(
            { buf, value ->
                buf.writeVarInt(value.entries.size)
                value.entries.forEach {
                    buf.writeUUID(it.operationId); buf.writeUUID(it.sellerId); buf.writeUUID(it.buyerId)
                    buf.writeUtf(it.species, 128); buf.writeVarLong(it.amount); buf.writeUtf(it.currency, 128)
                    buf.writeLong(it.completedAtEpochMilli)
                }
                buf.writeVarInt(value.page); buf.writeVarInt(value.totalPages)
                buf.writeBoolean(value.hasPrevious); buf.writeBoolean(value.hasNext)
            },
            { buf ->
                val count = buf.readVarInt().also { require(it in 0..20) }
                val entries = List(count) {
                    HistoryEntryDto(buf.readUUID(), buf.readUUID(), buf.readUUID(), buf.readUtf(128), buf.readVarLong(), buf.readUtf(128), buf.readLong())
                }
                HistoryResponsePayload(entries, buf.readVarInt(), buf.readVarInt(), buf.readBoolean(), buf.readBoolean())
            }
        )

    private fun encodeRequest(buf: RegistryFriendlyByteBuf, value: MarketPageRequest) {
        buf.writeVarInt(value.protocolVersion)
        buf.writeEnum(value.tab)
        buf.writeVarInt(value.page)
        buf.writeVarInt(value.pageSize)
        buf.writeEnum(value.filter)
        buf.writeEnum(value.sort)
        buf.writeUtf(value.search,64)
    }

    private fun decodeRequest(buf: RegistryFriendlyByteBuf) = MarketPageRequest(
        protocolVersion = buf.readVarInt(),
        tab = buf.readEnum(MarketTab::class.java),
        page = buf.readVarInt(),
        pageSize = buf.readVarInt(),
        filter = buf.readEnum(OfferFilter::class.java),
        sort = buf.readEnum(OfferSort::class.java),
        search=buf.readUtf(64)
    )

    private fun encodeResponse(buf: RegistryFriendlyByteBuf, value: MarketPageResponse) {
        buf.writeVarInt(value.protocolVersion)
        buf.writeEnum(value.tab)
        buf.writeVarInt(value.entries.size)
        value.entries.forEach { encodeEntry(buf, it) }
        buf.writeVarInt(value.total)
        buf.writeVarInt(value.page)
        buf.writeVarInt(value.pageSize)
        buf.writeVarInt(value.totalPages)
        buf.writeBoolean(value.hasPrevious)
        buf.writeBoolean(value.hasNext)
        buf.writeEnum(value.filter)
        buf.writeEnum(value.sort)
    }

    private fun decodeResponse(buf: RegistryFriendlyByteBuf): MarketPageResponse {
        val version = buf.readVarInt()
        require(version == MARKET_PROTOCOL_VERSION) { "unsupported market protocol version" }
        val tab = buf.readEnum(MarketTab::class.java)
        val count = buf.readVarInt()
        require(count in 0..50) { "invalid market entry count" }
        val entries = List(count) { decodeEntry(buf) }
        return MarketPageResponse(
            protocolVersion = version,
            tab = tab,
            entries = entries,
            total = buf.readVarInt(),
            page = buf.readVarInt(),
            pageSize = buf.readVarInt(),
            totalPages = buf.readVarInt(),
            hasPrevious = buf.readBoolean(),
            hasNext = buf.readBoolean(),
            filter = buf.readEnum(OfferFilter::class.java),
            sort = buf.readEnum(OfferSort::class.java)
        )
    }

    private fun encodeEntry(buf: RegistryFriendlyByteBuf, value: MarketEntryDto) {
        buf.writeUUID(value.offerId)
        buf.writeUUID(value.sellerId)
        buf.writeUtf(value.sellerName, 64)
        buf.writeUUID(value.pokemonId)
        buf.writeUtf(value.species, 128)
        buf.writeVarInt(value.level)
        buf.writeBoolean(value.shiny)
        buf.writeBoolean(value.alpha)
        buf.writeBoolean(value.legendary)
        buf.writeUtf(value.gender, 32)
        buf.writeUtf(value.nature, 128)
        buf.writeUtf(value.ability, 128)
        buf.writeVarInt(value.ivs.size)
        value.ivs.forEach(buf::writeVarInt)
        buf.writeVarInt(value.moves.size)
        value.moves.forEach { buf.writeUtf(it, 128) }
        buf.writeVarLong(value.price)
        buf.writeUtf(value.currency, 128)
        buf.writeLong(value.publishedAtEpochMilli)
        buf.writeLong(value.expiresAtEpochMilli)
        buf.writeBoolean(value.ownedByViewer)
        buf.writeBoolean(value.canBuy)
        buf.writeBoolean(value.canWithdraw)
    }

    private fun decodeEntry(buf: RegistryFriendlyByteBuf) = MarketEntryDto(
        offerId = buf.readUUID(),
        sellerId = buf.readUUID(),
        sellerName = buf.readUtf(64),
        pokemonId = buf.readUUID(),
        species = buf.readUtf(128),
        level = buf.readVarInt(),
        shiny = buf.readBoolean(),
        alpha = buf.readBoolean(),
        legendary = buf.readBoolean(),
        gender = buf.readUtf(32),
        nature = buf.readUtf(128),
        ability = buf.readUtf(128),
        ivs = List(buf.readVarInt().also { require(it == 6) }) { buf.readVarInt() },
        moves = List(buf.readVarInt().also { require(it in 0..4) }) { buf.readUtf(128) },
        price = buf.readVarLong(),
        currency = buf.readUtf(128),
        publishedAtEpochMilli = buf.readLong(),
        expiresAtEpochMilli = buf.readLong(),
        ownedByViewer = buf.readBoolean(),
        canBuy = buf.readBoolean(),
        canWithdraw = buf.readBoolean()
    )
}
