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
public record OrderListPacket(CpuListPage page, List<Entry> orders) implements CustomPacketPayload {
    public record Entry(java.util.UUID id, String description) {}

    public static final Type<OrderListPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "order_list"));

    public static final StreamCodec<FriendlyByteBuf, OrderListPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public OrderListPacket decode(FriendlyByteBuf buf) {
            var page = CpuListPage.read(buf);
            List<Entry> orders = new ArrayList<>(page.size());
            for (int i = 0; i < page.size(); i++) {
                orders.add(new Entry(buf.readUUID(), buf.readUtf(CpuListPage.MAX_CHARS)));
            }
            return new OrderListPacket(page, orders);
        }

        @Override
        public void encode(FriendlyByteBuf buf, OrderListPacket msg) {
            msg.page.write(buf, msg.orders.size());
            for (Entry row : msg.orders) {
                buf.writeUUID(row.id());
                buf.writeUtf(row.description(), CpuListPage.MAX_CHARS);
            }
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
