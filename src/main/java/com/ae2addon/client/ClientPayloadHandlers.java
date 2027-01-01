package com.ae2addon.client;

import com.ae2addon.cell.UnlimitedCellInventory;
import com.ae2addon.gui.InfiniteInterfaceScreen;
import com.ae2addon.gui.IntegratedCPUMenu;
import com.ae2addon.gui.Mode2ConfigScreen;
import com.ae2addon.network.FeederStatusPacket;
import com.ae2addon.network.LaneListPacket;
import com.ae2addon.network.Mode2ConfigPacket;
import com.ae2addon.network.OrderListPacket;
import appeng.api.stacks.AEKey;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;

/**
 * 客户端专属网络包处理器：所有 Minecraft / *Screen 引用集中在此，
 * 确保公共 packet 类与服务端类加载器零客户端符号耦合。
 */
public final class ClientPayloadHandlers {

    private ClientPayloadHandlers() {
    }

    public static void handleLaneList(LaneListPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            var mc = Minecraft.getInstance();
            if (mc.player != null && mc.player.containerMenu instanceof IntegratedCPUMenu menu) {
                menu.fullLanes = msg.lanes();
                menu.laneCount = msg.laneCount();
                menu.activeJobs = msg.activeJobs();
                menu.formed = msg.formed();
                menu.selectedLaneIndex = msg.selectedLaneIndex();
            }
        });
    }

    public static void handleOrderList(OrderListPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> {
            var mc = Minecraft.getInstance();
            if (mc.player != null && mc.player.containerMenu instanceof IntegratedCPUMenu menu) {
                menu.fullOrders = msg.orders();
            }
        });
    }

    public static void handleFeederStatus(FeederStatusPacket msg, IPayloadContext context) {
        context.enqueueWork(() -> InfiniteInterfaceScreen.handleStatus(msg.lines()));
    }

    public static void handleMode2PanelChunk(List<UnlimitedCellInventory.PanelItem> items,
            int chunkIndex, int totalChunks, IPayloadContext context) {
        context.enqueueWork(() -> Mode2ConfigScreen.handlePanelDataChunk(items, chunkIndex, totalChunks));
    }

    public static void handleMode2RuleData(boolean isTag, List<String> rules,
            boolean ruleInstant, IPayloadContext context) {
        context.enqueueWork(() -> Mode2ConfigScreen.handleRuleData(isTag, rules, ruleInstant));
    }

    public static void handleMode2BlacklistChunk(List<AEKey> keys,
            int chunkIndex, int totalChunks, IPayloadContext context) {
        context.enqueueWork(() -> Mode2ConfigScreen.handleBlacklistChunk(keys, chunkIndex, totalChunks));
    }
}
