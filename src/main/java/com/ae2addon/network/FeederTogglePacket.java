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
 * 主动输入/输出开关包（客户端 → 服务端）。校验已打开对应供料站菜单与距离。
 */
public record FeederTogglePacket(BlockPos pos, String which) implements CustomPacketPayload {

    public static final Type<FeederTogglePacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "feeder_toggle"));

    public static final StreamCodec<FriendlyByteBuf, FeederTogglePacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FeederTogglePacket decode(FriendlyByteBuf buf) {
            return new FeederTogglePacket(buf.readBlockPos(), buf.readUtf(32));
        }
        @Override
        public void encode(FriendlyByteBuf buf, FeederTogglePacket msg) {
            buf.writeBlockPos(msg.pos);
            buf.writeUtf(msg.which, 32);
        }
    };

    @Override
    public Type<FeederTogglePacket> type() {
        return TYPE;
    }

    public static void handle(FeederTogglePacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            if (!(player.containerMenu instanceof InfiniteInterfaceMenu menu) || !menu.stillValid(player)) return;
            var fh = menu.getFeeder();
            if (fh == null || !fh.getBlockPos().equals(msg.pos)) return;
            fh.toggleActive(msg.which);
        });
    }
}
