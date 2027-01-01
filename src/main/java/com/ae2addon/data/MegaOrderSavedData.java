package com.ae2addon.data;

import appeng.api.stacks.AEKey;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 巨型订单持久化（WorldSavedData）：退出重进存档后自动恢复订单队列。
 * <p>
 * 保存每个订单的完整状态（物品/总量/批次/进度/网格锚点），
 * 世界重进后由 BatchedCraftingQueue 懒加载恢复，从断点继续跑。
 */
public class MegaOrderSavedData extends SavedData {

    private static final String DATA_NAME = "ae2addon_mega_orders";

    private final List<OrderSnapshot> orders = new ArrayList<>();

    public static MegaOrderSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(MegaOrderSavedData::new, MegaOrderSavedData::load), DATA_NAME);
    }

    public void setOrders(List<OrderSnapshot> snapshots) {
        orders.clear();
        orders.addAll(snapshots);
        setDirty();
    }

    public List<OrderSnapshot> getOrders() {
        return orders;
    }

    @Override
    public @NotNull CompoundTag save(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (OrderSnapshot order : orders) {
            list.add(order.save(registries));
        }
        tag.put("orders", list);
        return tag;
    }

    public static MegaOrderSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        MegaOrderSavedData data = new MegaOrderSavedData();
        if (tag.contains("orders", Tag.TAG_LIST)) {
            for (Tag t : tag.getList("orders", Tag.TAG_COMPOUND)) {
                OrderSnapshot snap = OrderSnapshot.load((CompoundTag) t, registries);
                if (snap != null) {
                    data.orders.add(snap);
                }
            }
        }
        return data;
    }

    /** 保存请求端的序列化 link 和原批次索引。尾批大小可能不同，完成顺序也不固定。 */
    public record ActiveBatch(int index, CompoundTag link) {
        public java.util.UUID craftId() {
            return link.getUUID("craftId");
        }
    }

    public record Anchor(ResourceKey<Level> dimension, BlockPos pos, java.util.UUID coreId, boolean integrated) {}

    public static final class OrderSnapshot {
        public final java.util.UUID orderId;
        public final AEKey what;
        public final long totalAmount;
        public final long perBatch;
        public final ResourceKey<Level> dimension;
        public final Anchor anchor;
        public final java.util.BitSet completed;
        public final List<ActiveBatch> activeBatches;

        public OrderSnapshot(java.util.UUID orderId, AEKey what, long totalAmount, long perBatch,
                             ResourceKey<Level> dimension, Anchor anchor, java.util.BitSet completed,
                             List<ActiveBatch> activeBatches) {
            this.orderId = orderId;
            this.what = what;
            this.totalAmount = totalAmount;
            this.perBatch = perBatch;
            this.dimension = dimension;
            this.anchor = anchor;
            this.completed = (java.util.BitSet) completed.clone();
            this.activeBatches = List.copyOf(activeBatches);
        }

        public CompoundTag save(HolderLookup.Provider registries) {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("id", orderId);
            tag.put("what", what.toTagGeneric(registries));
            tag.putLong("total", totalAmount);
            tag.putLong("perBatch", perBatch);
            tag.putInt("done", completed.cardinality());
            tag.putLongArray("completed", completed.toLongArray());
            tag.putString("dim", dimension.location().toString());
            if (anchor != null) {
                tag.putInt("ax", anchor.pos().getX());
                tag.putInt("ay", anchor.pos().getY());
                tag.putInt("az", anchor.pos().getZ());
                tag.putString("anchorDim", anchor.dimension().location().toString());
                tag.putBoolean("integrated", anchor.integrated());
                if (anchor.coreId() != null) tag.putUUID("coreId", anchor.coreId());
            }
            ListTag active = new ListTag();
            for (ActiveBatch batch : activeBatches) {
                CompoundTag entry = new CompoundTag();
                entry.putInt("index", batch.index());
                entry.put("link", batch.link().copy());
                active.add(entry);
            }
            tag.put("active", active);
            return tag;
        }

        public static OrderSnapshot load(CompoundTag tag, HolderLookup.Provider registries) {
            try {
                AEKey what = AEKey.fromTagGeneric(registries, tag.getCompound("what"));
                long total = tag.getLong("total");
                long perBatch = tag.getLong("perBatch");
                if (what == null || total <= 0 || perBatch <= 0) return null;
                long count = (total - 1) / perBatch + 1;
                if (count > 10_000_000) return null; // maxBatchCount 配置上界
                var id = tag.hasUUID("id") ? tag.getUUID("id") : java.util.UUID.randomUUID();
                ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.parse(tag.getString("dim")));
                Anchor anchor = null;
                if (tag.contains("ax") && tag.contains("ay") && tag.contains("az")) {
                    ResourceKey<Level> anchorDim = tag.contains("anchorDim")
                            ? ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("anchorDim")))
                            : dim;
                    anchor = new Anchor(anchorDim, new BlockPos(tag.getInt("ax"), tag.getInt("ay"), tag.getInt("az")),
                            tag.hasUUID("coreId") ? tag.getUUID("coreId") : null,
                            !tag.contains("integrated") || tag.getBoolean("integrated"));
                }
                var completed = java.util.BitSet.valueOf(tag.getLongArray("completed"));
                if (!tag.contains("completed")) {
                    // 旧档只记录完成数，没有每批的 link 或索引。
                    completed.set(0, Math.clamp(tag.getInt("done"), 0, (int) count));
                }
                if (completed.length() > count) return null;
                List<ActiveBatch> active = new ArrayList<>();
                var seen = (java.util.BitSet) completed.clone();
                var ids = new java.util.HashSet<java.util.UUID>();
                for (var t : tag.getList("active", Tag.TAG_COMPOUND)) {
                    var entry = (CompoundTag) t;
                    int index = entry.getInt("index");
                    var link = entry.getCompound("link");
                    if (index < 0 || index >= count || seen.get(index) || !link.hasUUID("craftId")
                            || !link.getBoolean("req") || !ids.add(link.getUUID("craftId"))) return null;
                    seen.set(index);
                    active.add(new ActiveBatch(index, link.copy()));
                }
                return new OrderSnapshot(id, what, total, perBatch, dim, anchor, completed, active);
            } catch (RuntimeException e) {
                com.ae2addon.AE2Addon.LOGGER.warn("无法读取巨型订单快照", e);
                return null;
            }
        }
    }
}
