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
 * 接口 GUI 内联设置包（客户端 → 服务端）。校验已打开对应供料站菜单与距离。
 */
public record FeederSettingPacket(BlockPos pos, String key, long value) implements CustomPacketPayload {

    public static final Type<FeederSettingPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "feeder_setting"));

    public static final StreamCodec<FriendlyByteBuf, FeederSettingPacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FeederSettingPacket decode(FriendlyByteBuf buf) {
            return new FeederSettingPacket(buf.readBlockPos(), buf.readUtf(32), buf.readLong());
        }
        @Override
        public void encode(FriendlyByteBuf buf, FeederSettingPacket msg) {
            buf.writeBlockPos(msg.pos);
            buf.writeUtf(msg.key, 32);
            buf.writeLong(msg.value);
        }
    };

    @Override
    public Type<FeederSettingPacket> type() {
        return TYPE;
    }

    public static void handle(FeederSettingPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            if (!(player.containerMenu instanceof InfiniteInterfaceMenu menu) || !menu.stillValid(player)) return;
            var fh = menu.getFeeder();
            if (fh == null || !fh.getBlockPos().equals(msg.pos)) return;
            fh.setPerBlockParam(msg.key, msg.value);
        });
    }
}
