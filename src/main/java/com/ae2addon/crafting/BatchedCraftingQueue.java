package com.ae2addon.crafting;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import com.ae2addon.util.ChatLog;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 巨型订单队列：串行/并行推进所有被拆分的订单。
 */
public final class BatchedCraftingQueue {

    /** 队列内部提交标志（mixin 检查；服务端单线程，volatile 保险） */
    public static volatile boolean dispatchInProgress = false;

    private static final List<BatchedCraftingOrder> orders = new ArrayList<>();

    /** 已从存档恢复（按 server 实例：退回主菜单再进世界 = 新 server → 重新恢复） */
    private static net.minecraft.server.MinecraftServer lastRestoredServer = null;

    /** 保存节流计数器（每 20 tick ≈ 1 秒保存一次） */
    private static int saveCounter = 0;

    /** 已受理的延迟计划 ID（去重：机器 requester 会反复提交同一计划） */
    private static final Set<UUID> acceptedPlanIds = new HashSet<>();

    private BatchedCraftingQueue() {}

    public static boolean isPlanAccepted(UUID planId) {
        if (planId == null) {
            return false;
        }
        synchronized (acceptedPlanIds) {
            return acceptedPlanIds.contains(planId);
        }
    }

    public static void markPlanAccepted(UUID planId) {
        if (planId != null) {
            synchronized (acceptedPlanIds) {
                acceptedPlanIds.add(planId);
                if (acceptedPlanIds.size() > 200) {
                    acceptedPlanIds.clear();
                }
            }
        }
    }

    public static void add(BatchedCraftingOrder order) {
        synchronized (orders) {
            orders.add(order);
        }
        saveAll();
    }

    /** 服务端停止时清理所有跨存档静态状态。 */
    public static void clearAll() {
        synchronized (orders) {
            orders.clear();
        }
        synchronized (acceptedPlanIds) {
            acceptedPlanIds.clear();
        }
        lastRestoredServer = null;
        saveCounter = 0;
        dispatchInProgress = false;
    }

    public static ICraftingSubmitResult submitBypass(IGrid grid, ICraftingPlan plan,
                                                     ICraftingRequester requester,
                                                     IActionSource source) {
        dispatchInProgress = true;
        try {
            appeng.api.networking.crafting.ICraftingCPU target = findBestCpu(grid, plan);
            if (target == null) {
                target = createLaneForBatch(grid, plan);
            }
            return grid.getCraftingService().submitJob(plan, requester, target, false, source);
        } finally {
            dispatchInProgress = false;
        }
    }

    private static appeng.api.networking.crafting.ICraftingCPU createLaneForBatch(
            IGrid grid, ICraftingPlan plan) {
        for (var be : com.ae2addon.block.IntegratedCPURegistry.all()) {
            if (be.isRemoved() || !be.isFormed()) {
                continue;
            }
            try {
                var beGrid = be.getMainNode() == null ? null : be.getMainNode().getGrid();
                if (beGrid != grid) {
                    continue;
                }
            } catch (RuntimeException ignored) {
                continue;
            }
            var cpu = be.createAndRegisterLane();
            if (cpu != null && cpu.getAvailableStorage() >= plan.bytes()) {
                return cpu;
            }
        }
        return null;
    }

    private static appeng.api.networking.crafting.ICraftingCPU findBestCpu(
            IGrid grid, ICraftingPlan plan) {
        appeng.api.networking.crafting.ICraftingCPU best = null;
        long bestStorage = -1;
        for (var cpu : grid.getCraftingService().getCpus()) {
            if (cpu.isBusy()) {
                continue;
            }
            long storage = cpu.getAvailableStorage();
            if (storage >= plan.bytes() && storage > bestStorage) {
                bestStorage = storage;
                best = cpu;
            }
        }
        return best;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        ensureRestored(event.getServer());
        List<BatchedCraftingOrder> snapshot;
        synchronized (orders) {
            if (orders.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(orders);
        }
        if (++saveCounter % 20 == 0) {
            saveAll();
        }
        List<BatchedCraftingOrder> removed = new ArrayList<>();
        for (BatchedCraftingOrder order : snapshot) {
            if (order.getLevel() == null || order.getLevel().isClientSide) {
                continue;
            }
            boolean alive;
            try {
                alive = order.tick();
            } catch (RuntimeException e) {
                com.ae2addon.AE2Addon.LOGGER.error(
                        "[ae2addon] 巨型订单 tick 异常，已强制终止 what={}",
                        order.getWhat(), e);
                order.forceTerminate();
                alive = false;
            }
            if (!alive) {
                switch (order.getStatus()) {
                    case DONE -> ChatLog.ok(order.getLevel(), null,
                            "巨型订单全部 " + order.getBatchCount()
                                    + " 批已完成（" + order.getTotalAmount() + " 个）");
                    case FAILED -> ChatLog.err(order.getLevel(), null,
                            "巨型订单第 " + order.getCurrentBatchIndex()
                                    + " 批失败，订单已取消");
                    case CANCELLED -> ChatLog.warn(order.getLevel(), null,
                            "巨型订单批次被取消，剩余批次已终止");
                    default -> {}
                }
                removed.add(order);
            }
        }
        if (!removed.isEmpty()) {
            synchronized (orders) {
                orders.removeAll(removed);
            }
            for (BatchedCraftingOrder order : removed) {
                purgeFromSave(order);
            }
        }
    }

    private static void purgeFromSave(BatchedCraftingOrder removed) {
        try {
            var level = removed.getLevel();
            if (level == null || level.isClientSide) {
                return;
            }
            List<com.ae2addon.data.MegaOrderSavedData.OrderSnapshot> snapshots;
            synchronized (orders) {
                snapshots = new ArrayList<>();
                for (var o : orders) {
                    if (o.getLevel() == level) {
                        snapshots.add(o.snapshot());
                    }
                }
            }
            var data = com.ae2addon.data.MegaOrderSavedData.get(level);
            data.setOrders(snapshots);
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] 清理订单存档失败", e);
        }
    }

    public static int size() {
        synchronized (orders) {
            return orders.size();
        }
    }

    private static void ensureRestored(net.minecraft.server.MinecraftServer server) {
        if (server == null || server == lastRestoredServer) {
            return;
        }
        lastRestoredServer = server;
        synchronized (orders) {
            orders.removeIf(o -> o.getLevel() == null
                    || o.getLevel().getServer() != server);
        }
        synchronized (acceptedPlanIds) {
            acceptedPlanIds.clear();
        }
        try {
            var snapshots = new ArrayList<com.ae2addon.data.MegaOrderSavedData.OrderSnapshot>();
            for (var level : server.getAllLevels()) {
                snapshots.addAll(com.ae2addon.data.MegaOrderSavedData.get(level).getOrders());
            }
            List<BatchedCraftingOrder> restored = new ArrayList<>();
            for (var snap : snapshots) {
                var level = server.getLevel(snap.dimension);
                if (level == null) {
                    continue;
                }
                var order = BatchedCraftingOrder.restore(snap, level);
                if (order != null) {
                    restored.add(order);
                }
            }
            if (!restored.isEmpty()) {
                synchronized (orders) {
                    orders.addAll(restored);
                }
            }
            if (snapshots.isEmpty()) {
                com.ae2addon.AE2Addon.LOGGER.info(
                        "[ae2addon][debug] 巨型订单恢复检查：无待恢复订单");
            } else {
                com.ae2addon.AE2Addon.LOGGER.info(
                        "[ae2addon] 已恢复 {} 个巨型订单（断点续跑）", restored.size());
            }
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.warn("[ae2addon] 巨型订单恢复失败", e);
        }
    }

    private static void saveAll() {
        try {
            var byLevel = new HashMap<net.minecraft.server.level.ServerLevel,
                    List<com.ae2addon.data.MegaOrderSavedData.OrderSnapshot>>();
            synchronized (orders) {
                for (var order : orders) {
                    var level = order.getLevel();
                    if (level == null || level.isClientSide) {
                        continue;
                    }
                    byLevel.computeIfAbsent(level, k -> new ArrayList<>()).add(order.snapshot());
                }
            }
            for (var entry : byLevel.entrySet()) {
                var data = com.ae2addon.data.MegaOrderSavedData.get(entry.getKey());
                data.setOrders(entry.getValue());
            }
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.warn("[ae2addon] 巨型订单保存失败", e);
        }
    }

    public static List<BatchedCraftingOrder> getOrders() {
        return getOrders(null);
    }

    public static List<BatchedCraftingOrder> getOrders(@Nullable IGrid grid) {
        synchronized (orders) {
            var result = new ArrayList<BatchedCraftingOrder>(orders.size());
            for (var order : orders) {
                if (grid == null || order.sameGrid(grid)) {
                    result.add(order);
                }
            }
            return result;
        }
    }

    /** 订单面板用：按所属网格 + 过滤后索引取消订单（防止跨网络删错别人的订单）。 */
    public static void cancelOrder(@Nullable IGrid grid, int index) {
        if (index < 0) {
            return;
        }
        BatchedCraftingOrder target = null;
        synchronized (orders) {
            int matched = 0;
            for (var order : orders) {
                if (grid == null || order.sameGrid(grid)) {
                    if (matched == index) {
                        target = order;
                        break;
                    }
                    matched++;
                }
            }
        }
        if (target != null) {
            target.cancelOrder();
        }
    }

    public static void cancelOrder(int index) {
        cancelOrder(null, index);
    }
}
