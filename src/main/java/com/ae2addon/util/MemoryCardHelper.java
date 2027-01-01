package com.ae2addon.util;

import appeng.api.orientation.RelativeSide;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.items.misc.WrappedGenericStack;
import appeng.items.tools.MemoryCardItem;
import com.ae2addon.AE2Addon;
import com.ae2addon.block.FeederHost;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * AE2 内存卡 / 配置存储卡对 ME 接口（无限级）的逻辑配置复制粘贴。
 * <p>
 * 仅复制/粘贴逻辑配置（参数、开关、抽取方向、虚拟标记、每标记独立目标）。
 * 不复制物理编码样板与升级卡，杜绝无消耗刷卡/刷样板与覆盖销毁目标物品。
 */
public final class MemoryCardHelper {

    public static final String CFG_KEY = "ae2addon:cfg";

    private MemoryCardHelper() {
    }

    /** 复制（写入卡）：AE2 惯例 shift+右键。 */
    public static boolean handleCopy(FeederHost feeder, Player player, ItemStack card) {
        if (feeder == null || player == null || card.isEmpty()) {
            return false;
        }
        HolderLookup.Provider registries = feeder.getLevel() != null
                ? feeder.getLevel().registryAccess()
                : player.level().registryAccess();
        try {
            CompoundTag cfg = new CompoundTag();
            exportConfig(feeder, cfg, registries);
            CustomData.update(DataComponents.CUSTOM_DATA, card, cardTag -> {
                cardTag.put(CFG_KEY, cfg);
                cardTag.putString("ae2addon:name", "ME接口(无限级)");
            });
            notify(player, card, false);
            AE2Addon.LOGGER.info(
                    "[ae2addon] 配置卡复制: 参数=({},{},{}) 开关=({},{},{}) 方向={} 标记数={} 目标数={}",
                    feeder.pStockTarget(), feeder.pRestockInterval(), feeder.pFeedBudget(),
                    feeder.activeExtract(), feeder.activeFeed(), feeder.activeMarkerFeed(),
                    feeder.extractSide(),
                    cfg.getList("markers", Tag.TAG_COMPOUND).size(),
                    cfg.getList("markerTargets", Tag.TAG_COMPOUND).size());
        } catch (RuntimeException e) {
            AE2Addon.LOGGER.warn("[ae2addon] 配置卡复制失败", e);
        }
        return true;
    }

    /** 粘贴（读取卡 → 写入接口）：AE2 惯例普通右键。 */
    public static boolean handlePaste(FeederHost feeder, Player player, ItemStack card) {
        if (feeder == null || player == null || card.isEmpty()) {
            return false;
        }
        CustomData data = card.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = data.isEmpty() ? null : data.copyTag();
        if (tag == null || !tag.contains(CFG_KEY)) {
            player.displayClientMessage(Component.translatable("message.ae2addon.config.empty"), false);
            return true;
        }
        HolderLookup.Provider registries = feeder.getLevel() != null
                ? feeder.getLevel().registryAccess()
                : player.level().registryAccess();
        try {
            CompoundTag cfg = tag.getCompound(CFG_KEY);
            importConfig(feeder, cfg, registries);
            notify(player, card, true);
            AE2Addon.LOGGER.info(
                    "[ae2addon] 配置卡粘贴: 参数=({},{},{}) 开关=({},{},{}) 方向={} 标记数={} 目标数={}",
                    feeder.pStockTarget(), feeder.pRestockInterval(), feeder.pFeedBudget(),
                    feeder.activeExtract(), feeder.activeFeed(), feeder.activeMarkerFeed(),
                    feeder.extractSide(),
                    cfg.getList("markers", Tag.TAG_COMPOUND).size(),
                    cfg.getList("markerTargets", Tag.TAG_COMPOUND).size());
        } catch (RuntimeException e) {
            AE2Addon.LOGGER.warn("[ae2addon] 配置卡粘贴失败", e);
        }
        return true;
    }

    private static void notify(Player player, ItemStack card, boolean loaded) {
        if (card.getItem() instanceof MemoryCardItem mci) {
            mci.notifyUser(player, loaded
                    ? appeng.api.implementations.items.MemoryCardMessages.SETTINGS_LOADED
                    : appeng.api.implementations.items.MemoryCardMessages.SETTINGS_SAVED);
        } else {
            player.displayClientMessage(Component.translatable(
                    loaded ? "message.ae2addon.config.loaded" : "message.ae2addon.config.saved"), false);
        }
    }

    private static void exportConfig(FeederHost feeder, CompoundTag cfg, HolderLookup.Provider registries) {
        cfg.putLong("pStockTarget", feeder.pStockTarget());
        cfg.putInt("pRestockInterval", feeder.pRestockInterval());
        cfg.putInt("pFeedBudget", feeder.pFeedBudget());
        cfg.putBoolean("activeExtract", feeder.activeExtract());
        cfg.putBoolean("activeFeed", feeder.activeFeed());
        cfg.putBoolean("activeMarkerFeed", feeder.activeMarkerFeed());
        cfg.putString("extractSide", feeder.extractSide().name());

        ListTag markerList = new ListTag();
        var markerInv = feeder.getMarkerInventory();
        for (int i = 0; i < markerInv.getContainerSize(); i++) {
            ItemStack st = markerInv.getItem(i);
            if (!st.isEmpty()) {
                AEKey key = extractMarkerKey(st);
                if (key != null) {
                    CompoundTag ent = new CompoundTag();
                    ent.putInt("Slot", i);
                    WrappedGenericStack.wrap(key, 1).save(registries, ent);
                    markerList.add(ent);
                }
            }
        }
        cfg.put("markers", markerList);

        ListTag targetList = new ListTag();
        for (var e : feeder.markerTargetsSnapshot().entrySet()) {
            CompoundTag ent = new CompoundTag();
            ent.put("Key", WrappedGenericStack.wrap(e.getKey(), 1).save(registries, new CompoundTag()));
            ent.putLong("Target", e.getValue());
            targetList.add(ent);
        }
        cfg.put("markerTargets", targetList);
    }

    private static void importConfig(FeederHost feeder, CompoundTag cfg, HolderLookup.Provider registries) {
        if (cfg.contains("pStockTarget")) {
            feeder.pStockTarget(cfg.getLong("pStockTarget"));
        }
        if (cfg.contains("pRestockInterval")) {
            feeder.pRestockInterval(cfg.getInt("pRestockInterval"));
        }
        if (cfg.contains("pFeedBudget")) {
            feeder.pFeedBudget(cfg.getInt("pFeedBudget"));
        }
        if (cfg.contains("activeExtract")) {
            feeder.setActiveExtract(cfg.getBoolean("activeExtract"));
        }
        if (cfg.contains("activeFeed")) {
            feeder.setActiveFeed(cfg.getBoolean("activeFeed"));
        }
        if (cfg.contains("activeMarkerFeed")) {
            feeder.setActiveMarkerFeed(cfg.getBoolean("activeMarkerFeed"));
        }
        if (cfg.contains("extractSide")) {
            try {
                feeder.setExtractSide(RelativeSide.valueOf(cfg.getString("extractSide")));
            } catch (RuntimeException ignored) {
                feeder.setExtractSide(RelativeSide.FRONT);
            }
        }

        var markerInv = feeder.getMarkerInventory();
        markerInv.clearContent();
        ListTag markerList = cfg.getList("markers", Tag.TAG_COMPOUND);
        for (int i = 0; i < markerList.size(); i++) {
            CompoundTag ent = markerList.getCompound(i);
            int slot = ent.getInt("Slot");
            if (slot < 0 || slot >= markerInv.getContainerSize()) {
                continue;
            }
            ItemStack st = ItemStack.parseOptional(registries, ent);
            AEKey key = extractMarkerKey(st);
            if (key != null) {
                markerInv.setItem(slot, WrappedGenericStack.wrap(key, 1));
            }
        }

        feeder.markerTargetsClear();
        ListTag targetList = cfg.getList("markerTargets", Tag.TAG_COMPOUND);
        for (int i = 0; i < targetList.size(); i++) {
            CompoundTag ent = targetList.getCompound(i);
            try {
                ItemStack st = ItemStack.parseOptional(registries, ent.getCompound("Key"));
                if (st.getItem() instanceof WrappedGenericStack wgs) {
                    AEKey wrapped = wgs.unwrapWhat(st);
                    if (wrapped != null) {
                        feeder.markerTargetsPut(wrapped, ent.getLong("Target"));
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        feeder.setChanged();
    }

    private static AEKey extractMarkerKey(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        if (stack.getItem() instanceof WrappedGenericStack wgs) {
            return wgs.unwrapWhat(stack);
        }
        return AEItemKey.of(stack);
    }
}
