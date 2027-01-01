package com.ae2addon.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * 巨型订单列表同步包（服务端 → 客户端）。
 */
public record OrderListPacket(List<String> orders) implements CustomPacketPayload {

    private static final int MAX_ORDERS = 4096;
    private static final int MAX_STR_LEN = 4096;

    public static final Type<OrderListPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "order_list"));

    public static final StreamCodec<FriendlyByteBuf, OrderListPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public OrderListPacket decode(FriendlyByteBuf buf) {
            int size = buf.readVarInt();
            if (size < 0 || size > MAX_ORDERS) {
                throw new IllegalArgumentException("Invalid order list size: " + size);
            }
            List<String> orders = new ArrayList<>(size);
            for (int i = 0; i < size; i++) orders.add(buf.readUtf(MAX_STR_LEN));
            return new OrderListPacket(orders);
        }
        @Override
        public void encode(FriendlyByteBuf buf, OrderListPacket msg) {
            buf.writeVarInt(msg.orders.size());
            for (String s : msg.orders) buf.writeUtf(s, MAX_STR_LEN);
        }
    };

    @Override
    public Type<OrderListPacket> type() {
        return TYPE;
    }

    public static void handle(OrderListPacket msg, IPayloadContext context) {
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            com.ae2addon.client.ClientPayloadHandlers.handleOrderList(msg, context);
        }
    }
}
