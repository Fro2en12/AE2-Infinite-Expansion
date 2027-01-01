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
 * 每标记缓存目标设置包（客户端 → 服务端）。校验已打开对应供料站菜单、距离与已解锁槽位范围。
 */
public record FeederTargetPacket(BlockPos pos, int markerIndex, long target) implements CustomPacketPayload {

    public static final Type<FeederTargetPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "feeder_target"));

    public static final StreamCodec<FriendlyByteBuf, FeederTargetPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FeederTargetPacket decode(FriendlyByteBuf buf) {
            return new FeederTargetPacket(buf.readBlockPos(), buf.readInt(), buf.readLong());
        }
        @Override
        public void encode(FriendlyByteBuf buf, FeederTargetPacket msg) {
            buf.writeBlockPos(msg.pos);
            buf.writeInt(msg.markerIndex);
            buf.writeLong(msg.target);
        }
    };

    @Override
    public Type<FeederTargetPacket> type() {
        return TYPE;
    }

    public static void handle(FeederTargetPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            if (!(player.containerMenu instanceof InfiniteInterfaceMenu menu) || !menu.stillValid(player)) return;
            var fh = menu.getFeeder();
            if (fh == null || !fh.getBlockPos().equals(msg.pos)) return;
            int maxSlots = 9 + fh.capacityCards() * 9;
            if (msg.markerIndex < 0 || msg.markerIndex >= maxSlots) return;
            fh.setMarkerTarget(msg.markerIndex, msg.target);
        });
    }
}
