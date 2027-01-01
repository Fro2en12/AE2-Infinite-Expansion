package com.ae2addon.network;

import com.ae2addon.block.AssemblerCoreBE;
import com.ae2addon.gui.AssemblerMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 装配处理器样板槽翻页包（客户端 → 服务端）。校验已打开对应菜单、距离与页码范围，并经 menu.setPageServer 先回写旧页防吞样板。
 */
public record AssemblerPagePacket(BlockPos pos, int page) implements CustomPacketPayload {

    public static final Type<AssemblerPagePacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("ae2addon", "assembler_page"));

    public static final StreamCodec<FriendlyByteBuf, AssemblerPagePacket> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public AssemblerPagePacket decode(FriendlyByteBuf buf) {
            return new AssemblerPagePacket(buf.readBlockPos(), buf.readVarInt());
        }

        @Override
        public void encode(FriendlyByteBuf buf, AssemblerPagePacket msg) {
            buf.writeBlockPos(msg.pos);
            buf.writeVarInt(msg.page);
        }
    };

    @Override
    public Type<AssemblerPagePacket> type() {
        return TYPE;
    }

    public static void handle(AssemblerPagePacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            if (!(player.containerMenu instanceof AssemblerMenu menu) || !menu.stillValid(player)) {
                return;
            }
            if (menu.getCore() == null || !menu.getCore().getBlockPos().equals(msg.pos)) {
                return;
            }
            if (msg.page < 0 || msg.page >= AssemblerCoreBE.PAGES) {
                return;
            }
            menu.setPageServer(msg.page);
        });
    }
}
