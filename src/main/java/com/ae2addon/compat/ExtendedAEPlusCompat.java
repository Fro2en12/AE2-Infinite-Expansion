package com.ae2addon.compat;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.fml.ModList;

/**
 * ExtendedAE+ 可选集成（2026-08-28 sensei）：
 * - 频道卡（channel_card）：接口无线连网（无线收发器主端），无需接线
 * - 虚拟合成卡（virtual_crafting_card）：最后一次发配瞬间结束任务
 * compileOnly 类型只能在检测到模组后通过 Bridge 加载。
 */
public final class ExtendedAEPlusCompat {

    private ExtendedAEPlusCompat() {
    }

    public static boolean isLoaded() {
        return ModList.get().isLoaded("extendedae_plus");
    }

    /** 频道卡物品（注册表查询，未装返回 null）。 */
    public static Item channelCard() {
        if (!isLoaded()) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(
                ResourceLocation.fromNamespaceAndPath("extendedae_plus", "channel_card"));
        return item == net.minecraft.world.item.Items.AIR ? null : item;
    }

    /** 虚拟合成卡物品（注册表查询，未装返回 null）。 */
    public static Item virtualCraftingCard() {
        if (!isLoaded()) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(
                ResourceLocation.fromNamespaceAndPath("extendedae_plus", "virtual_crafting_card"));
        return item == net.minecraft.world.item.Items.AIR ? null : item;
    }

    /** JVM 验证外层类时不能解析可选模组的类型，相关调用全部放在 Bridge 内。 */
    public static final class ChannelLink {

        private Object link;

        public void update(
                java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntity> beSup,
                java.util.function.Supplier<appeng.api.networking.IGridNode> nodeSup,
                net.minecraft.world.item.ItemStack cardStack) {
            if (!isLoaded()) {
                link = null;
                return;
            }
            try {
                long channel = (cardStack != null && !cardStack.isEmpty())
                        ? Bridge.getChannel(cardStack)
                        : -1L;
                if (channel <= 0) {
                    disconnect();
                    return;
                }
                if (link == null) {
                    link = Bridge.createLink(beSup, nodeSup);
                }
                Bridge.updateLink(link, channel);
            } catch (RuntimeException | LinkageError ignored) {
                disconnect();
            }
        }

        public void disconnect() {
            Object current = link;
            link = null;
            if (!isLoaded() || current == null) {
                return;
            }
            try {
                Bridge.closeLink(current);
            } catch (RuntimeException | LinkageError ignored) {
            }
        }

        public void unload() {
            disconnect();
        }
    }

    private static final class Bridge {

        private Bridge() {
        }

        static long getChannel(net.minecraft.world.item.ItemStack cardStack) {
            return com.extendedae_plus.ae.items.ChannelCardItem.getChannel(cardStack);
        }

        static Object createLink(
                java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntity> beSup,
                java.util.function.Supplier<appeng.api.networking.IGridNode> nodeSup) {
            var endpoint = new com.extendedae_plus.wireless.endpoint.GenericNodeEndpointImpl(
                    beSup, nodeSup);
            return new com.extendedae_plus.wireless.WirelessSlaveLink(endpoint);
        }

        static void updateLink(Object link, long channel) {
            var slave = (com.extendedae_plus.wireless.WirelessSlaveLink) link;
            slave.setFrequency(channel);
            slave.updateStatus();
        }

        static void closeLink(Object link) {
            ((com.extendedae_plus.wireless.WirelessSlaveLink) link).onUnloadOrRemove();
        }
    }
}
