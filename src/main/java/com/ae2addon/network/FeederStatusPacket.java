package com.ae2addon.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * ME 接口（无限级）蓄水池状态同步包（服务端 → 客户端）。
 */
public record FeederStatusPacket(List<String> lines) implements CustomPacketPayload {

    private static final int MAX_LINES = 256;
    private static final int MAX_STR_LEN = 4096;

    public static final Type<FeederStatusPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "feeder_status"));

    public static final StreamCodec<FriendlyByteBuf, FeederStatusPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FeederStatusPacket decode(FriendlyByteBuf buf) {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_LINES) {
                throw new IllegalArgumentException("Invalid feeder status line count: " + count);
            }
            List<String> lines = new ArrayList<>(count);
            for (int i = 0; i < count; i++) lines.add(buf.readUtf(MAX_STR_LEN));
            return new FeederStatusPacket(lines);
        }
        @Override
        public void encode(FriendlyByteBuf buf, FeederStatusPacket msg) {
            buf.writeVarInt(msg.lines.size());
            for (String line : msg.lines) buf.writeUtf(line, MAX_STR_LEN);
        }
    };

    @Override
    public Type<FeederStatusPacket> type() {
        return TYPE;
    }

    public static void handle(FeederStatusPacket msg, IPayloadContext context) {
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            com.ae2addon.client.ClientPayloadHandlers.handleFeederStatus(msg, context);
        }
    }
}
