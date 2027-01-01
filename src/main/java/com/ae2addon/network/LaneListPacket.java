package com.ae2addon.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * 量子分裂线程完整列表同步包（服务端 → 客户端）。
 */
public record LaneListPacket(List<String> lanes, int laneCount, int activeJobs,
                             boolean formed, int selectedLaneIndex) implements CustomPacketPayload {

    private static final int MAX_LANES = 4096;
    private static final int MAX_STR_LEN = 4096;

    public static final Type<LaneListPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "lane_list"));

    public static final StreamCodec<FriendlyByteBuf, LaneListPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public LaneListPacket decode(FriendlyByteBuf buf) {
            int size = buf.readVarInt();
            if (size < 0 || size > MAX_LANES) {
                throw new IllegalArgumentException("Invalid lane list size: " + size);
            }
            List<String> lanes = new ArrayList<>(size);
            for (int i = 0; i < size; i++) lanes.add(buf.readUtf(MAX_STR_LEN));
            return new LaneListPacket(lanes, buf.readVarInt(), buf.readVarInt(),
                    buf.readBoolean(), buf.readVarInt());
        }
        @Override
        public void encode(FriendlyByteBuf buf, LaneListPacket msg) {
            buf.writeVarInt(msg.lanes.size());
            for (String s : msg.lanes) buf.writeUtf(s, MAX_STR_LEN);
            buf.writeVarInt(msg.laneCount);
            buf.writeVarInt(msg.activeJobs);
            buf.writeBoolean(msg.formed);
            buf.writeVarInt(msg.selectedLaneIndex);
        }
    };

    @Override
    public Type<LaneListPacket> type() {
        return TYPE;
    }

    public static void handle(LaneListPacket msg, IPayloadContext context) {
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            com.ae2addon.client.ClientPayloadHandlers.handleLaneList(msg, context);
        }
    }
}
