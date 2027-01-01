package com.ae2addon.network;

import com.ae2addon.gui.InfiniteInterfaceMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 「退回网络」按钮包（客户端 → 服务端）。校验玩家已打开对应供料站菜单且仍在距离内。
 */
public record FeederReturnPacket(BlockPos pos) implements CustomPacketPayload {

    public static final Type<FeederReturnPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "feeder_return"));

    public static final StreamCodec<FriendlyByteBuf, FeederReturnPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FeederReturnPacket decode(FriendlyByteBuf buf) {
            return new FeederReturnPacket(buf.readBlockPos());
        }

        @Override
        public void encode(FriendlyByteBuf buf, FeederReturnPacket msg) {
            buf.writeBlockPos(msg.pos);
        }
    };

    @Override
    public Type<FeederReturnPacket> type() {
        return TYPE;
    }

    public static void handle(FeederReturnPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            if (!(player.containerMenu instanceof InfiniteInterfaceMenu menu) || !menu.stillValid(player)) return;
            var fh = menu.getFeeder();
            if (fh == null || !fh.getBlockPos().equals(msg.pos)) return;
            fh.returnAllToNetwork();
        });
    }
}
