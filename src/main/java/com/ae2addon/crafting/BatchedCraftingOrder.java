package com.ae2addon.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.CraftingPlan;
import appeng.crafting.execution.CraftingSubmitResult;
import com.ae2addon.util.ChatLog;
import appeng.blockentity.crafting.CraftingBlockEntity;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import com.ae2addon.block.IntegratedCPUBE;
import com.ae2addon.data.MegaOrderSavedData.ActiveBatch;
import com.ae2addon.data.MegaOrderSavedData.Anchor;
import com.ae2addon.data.MegaOrderSavedData.OrderSnapshot;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

/**
 * 巨型订单（自动分批）：一个下单量超 long 记账上限的订单，
 * 被拆成多个安全批次，由 BatchedCraftingQueue 推进执行。
 * <p>
 * 执行模型（2026-08-20 并行化）：<b>有限并行</b>——同时最多
 * {@link #MAX_CONCURRENT} 个批次在跑（各自独立模拟+提交+link 跟踪），
 * 完成一批立即补一批，直到全部完成。全程异步，不阻塞服务端线程。
 * <p>
 * 状态机：QUEUED → RUNNING（批次窗口推进）→ DONE / FAILED / CANCELLED
 */
public final class BatchedCraftingOrder {

    public enum Status {
        QUEUED, RUNNING, DONE, FAILED, CANCELLED
    }

    /** 单批材料需求安全上限：Long.MAX/4，给执行层（批量推送 N×）留足余量 */
    public static final long SAFE_LIMIT = Long.MAX_VALUE / 4;

    /**
     * 超限判定/拆批基准（2026-08-27 sensei 拍板）：真溢出线 = 2^63-1 = Long.MAX。
     * 需求 2^63 → 拆成 (2^63-1)+1；2^64 → (2^63-1)×2+2。
     * 不用 SAFE_LIMIT(Long.MAX/4) 或 Long.MAX/2——那些只是保守余量，
     * 会误伤 10^16~10^18 级合法订单（AE2-VM 精确计算不溢出）。
     */
    public static final long OVERFLOW_THRESHOLD = Long.MAX_VALUE;

    /** 单个巨型订单的最大批次数（config maxBatchCount 热加载，防呆：超出则拒绝，避免天文数字批次） */
    private static volatile int MAX_BATCH_COUNT = 1_000_000;

    /**
     * 并行度：同时执行的批次数（config maxConcurrent，0 = 无限制全发）。
     * 2026-08-27 21:14 sensei 拍板无限制：lane 回收已修复（reapIdleLanes 对
     * link canceled 的 lane 强制 cancelJob + 回收），全发不再泄漏；
     * 21:17 改为 config 可配（maxConcurrent=0 无限制）。接受主线程 tick 开销。
     */
    public static volatile int MAX_CONCURRENT = Integer.MAX_VALUE;

    /** 配置热加载时由 AE2AddonConfig 调用（更新并行度/批数上限）。 */
    public static void applyConfig() {
        MAX_CONCURRENT = com.ae2addon.config.AE2AddonConfig.maxConcurrent();
        MAX_BATCH_COUNT = com.ae2addon.config.AE2AddonConfig.maxBatchCount();
    }

    /**
     * 批次模拟复用缓存（2026-08-22）：key=批次量，value=该量第一次模拟的真计划。
     * 同量批次后续直接用 {@link #copyPlan} 深拷贝提交，不再重复跑全量模拟
     * （AE2 模拟含配方树遍历+库存检查，是巨型订单最大的单帧开销）。
     * 计划是不可变记录（CraftingPlan），深拷贝只复制 KeyCounter/Map 引用结构，成本极低。
     * 按订单实例持有：订单结束即随对象回收。
     */
    private final Map<Long, ICraftingPlan> simulatedPlans = new HashMap<>();

    /**
     * 正在跑真实模拟的批次量集合（2026-08-22）：全发模式下若每批都启动真实模拟，
     * CRAFTING_POOL 串行处理几百个模拟成为瓶颈（434 批 → 前 24 秒 0 进度）。
     * 同量批次只允许 1 个真实模拟，其余 {@link BatchProgress#waitingTemplate} 等模板。
     */
    private final java.util.Set<Long> simulatingAmounts = new HashSet<>();

    private final ServerLevel level;
    private IGrid grid;
    private IGridNode simNode;
    private final AEKey what;
    private final long totalAmount;
    private final ICraftingRequester requester;
    private BatchedRequester fallbackRequester;
    private final IActionSource source;
    private final List<Long> batchAmounts;
    private final List<BatchProgress> running = new ArrayList<>();

    private final java.util.UUID orderId;
    private Anchor anchor;
    private final java.util.BitSet completed = new java.util.BitSet();
    private final java.util.BitSet restoredIndices = new java.util.BitSet();
    private final List<ActiveBatch> pendingReattach = new ArrayList<>();
    private boolean progressChanged;

    public java.util.UUID getOrderId() {
        return orderId;
    }

    boolean consumeProgressChange() {
        boolean changed = progressChanged;
        progressChanged = false;
        return changed;
    }

    /** 强制终止（队列 tick 异常时兜底）：标记失败并取消进行中批次。 */
    public void forceTerminate() {
        status = Status.FAILED;
        cancelRunning();
    }

    private int nextBatchIndex = 0;
    private int completedCount = 0;
    private Status status = Status.QUEUED;
    private long busySinceTick = Long.MIN_VALUE;
    private long nextRetryTick = Long.MIN_VALUE;
    private long lastBusyLogTick = Long.MIN_VALUE;
    private int busyBackoffTicks;

    /** 单个批次的运行状态 */
    private static final class BatchProgress {
        final int index;
        final long amount;
        Future<ICraftingPlan> pendingSimulation;
        ICraftingLink link;
        /** 同量批次正在模拟 → 等待模板（不重复模拟，见 simulatingAmounts） */
        boolean waitingTemplate;

        BatchProgress(int index, long amount) {
            this.index = index;
            this.amount = amount;
        }
    }

    private BatchedCraftingOrder(java.util.UUID orderId, ServerLevel level, IGrid grid, IGridNode simNode,
                                 AEKey what, long totalAmount,
                                 ICraftingRequester requester, IActionSource source,
                                 List<Long> batchAmounts) {
        this.orderId = orderId;
        this.level = level;
        this.grid = grid;
        this.simNode = simNode;
        this.what = what;
        this.totalAmount = totalAmount;
        this.requester = requester;
        this.source = source;

        this.batchAmounts = batchAmounts;
    }

    /** 未绑定的恢复订单不能显示在其他网格中，也不能从其他网格取消。 */
    public boolean sameGrid(IGrid target) {
        return target != null && grid == target;
    }

    private static long computeBatchCount(long total, long perBatch) {
        if (total <= 0 || perBatch <= 0) {
            return -1L;
        }
        return (total - 1L) / perBatch + 1L;
    }

    private static List<Long> splitBatches(long total, long perBatch) {
        long count = computeBatchCount(total, perBatch);
        if (count <= 0 || count > MAX_BATCH_COUNT) {
            return List.of();
        }
        List<Long> batches = new ArrayList<>((int) count);
        long remaining = total;
        while (remaining > 0) {
            long batch = Math.min(perBatch, remaining);
            batches.add(batch);
            remaining -= batch;
        }
        return batches;
    }

    /** 按原批次编号恢复，禁止仅按完成数量回退后重发在途任务。 */
    public static BatchedCraftingOrder restore(
            com.ae2addon.data.MegaOrderSavedData.OrderSnapshot snapshot,
            ServerLevel level) {
        long batchCount = computeBatchCount(snapshot.totalAmount, snapshot.perBatch);
        if (batchCount <= 0 || batchCount > MAX_BATCH_COUNT) {
            return null;
        }
        List<Long> batches = splitBatches(snapshot.totalAmount, snapshot.perBatch);
        if (batches.isEmpty()) {
            return null;
        }
        var order = new BatchedCraftingOrder(snapshot.orderId, level, null, null,
                snapshot.what, snapshot.totalAmount, null, IActionSource.empty(), batches);
        order.completed.or(snapshot.completed);
        order.completedCount = order.completed.cardinality();
        order.pendingReattach.addAll(snapshot.activeBatches);
        for (var batch : snapshot.activeBatches) order.restoredIndices.set(batch.index());
        order.anchor = snapshot.anchor;
        if (order.anchor == null) {
            com.ae2addon.AE2Addon.LOGGER.warn("巨型订单 {} 缺少原网络锚点，暂停自动派发", order.orderId);
        }
        return order;
    }

    public OrderSnapshot snapshot() {
        var active = new ArrayList<>(pendingReattach);
        var done = (java.util.BitSet) completed.clone();
        for (var batch : running) {
            if (batch.link == null) continue; // 尚未提交的模拟无需持久化
            if (batch.link.isDone()) {
                done.set(batch.index);
            } else {
                var tag = new net.minecraft.nbt.CompoundTag();
                // AE2 构造请求端强制要求 req=true，不能使用 CPU 端的序列化标签。
                batch.link.writeToNBT(tag);
                active.add(new ActiveBatch(batch.index, tag));
            }
        }
        return new OrderSnapshot(orderId, what, totalAmount, batchAmounts.get(0),
                level.dimension(), anchor, done, active);
    }

    /**
     * 从已损坏（超限）的 plan 创建分批订单；无需拆分时返回 null。
     */
    public static BatchedCraftingOrder create(ICraftingPlan badPlan,
                                              ICraftingRequester requester,
                                              IActionSource source) {
        if (badPlan == null || requester == null) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: 参数为空 plan={} requester={}",
                    badPlan == null ? "null" : "set",
                    requester == null ? "null" : requester.getClass().getSimpleName());
            return null;
        }
        IGridNode node;
        try {
            node = requester.getActionableNode();
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: getActionableNode 异常 requester={} err={}",
                    requester.getClass().getSimpleName(), e.toString());
            return null;
        }
        if (node == null || node.getGrid() == null) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: 节点/网格为空 requester={} node={}",
                    requester.getClass().getSimpleName(), node == null ? "null" : "set");
            return null;
        }
        ServerLevel level = node.getLevel();
        if (level == null) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: level 为空 requester={}",
                    requester.getClass().getSimpleName());
            return null;
        }
        var finalOutput = badPlan.finalOutput();
        if (finalOutput == null || finalOutput.what() == null || finalOutput.amount() <= 0) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: finalOutput 无效 requester={}",
                    requester.getClass().getSimpleName());
            return null;
        }

        IGrid grid = node.getGrid();
        // 2026-08-27：拆批粒度用 OVERFLOW_THRESHOLD（Long.MAX/2，接近真溢出 2^63）
        // 而非 SAFE_LIMIT——SAFE_LIMIT 拆太细，10^18 级订单会拆出 43 万批超上限；
        // 每批允许到接近溢出线，批数可控（10^18 订单约 217 批）。
        long perBatch;
        try {
            perBatch = RequirementCalculator.maxSafeBatch(
                    grid, finalOutput.what(), finalOutput.amount(), OVERFLOW_THRESHOLD);
        } catch (RuntimeException e) {
            // 2026-08-27：VM 环境下配方树/缓存异常时 create 会静默失败导致
            // 订单放行原版（超限不拆批）。记录异常便于定位。
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: maxSafeBatch 异常 what={} amount={} err={}",
                    finalOutput.what(), finalOutput.amount(), e.toString());
            return null;
        }
        if (perBatch >= finalOutput.amount()) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: perBatch>=amount 无法拆批 what={} amount={} perBatch={}",
                    finalOutput.what(), finalOutput.amount(), perBatch);
            return null;
        }

        long batchCount = computeBatchCount(finalOutput.amount(), perBatch);
        if (batchCount <= 1 || batchCount > MAX_BATCH_COUNT) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] create: 批数异常无法拆批 what={} amount={} perBatch={} 批数={}",
                    finalOutput.what(), finalOutput.amount(), perBatch, batchCount);
            return null;
        }
        List<Long> batches = splitBatches(finalOutput.amount(), perBatch);
        if (batches.size() <= 1) {
            return null;
        }

        var order = new BatchedCraftingOrder(java.util.UUID.randomUUID(), level, grid, null, finalOutput.what(),
                finalOutput.amount(), requester, source, batches);
        order.anchor = findAnchor(grid);
        return order;
    }

    /**
     * requester 为 null 时（VM 提交路径）用 grid 直接构造分批订单。
     * 2026-08-27：VM 环境 submitJob 的 requester=null → create() 直接失败
     * （sensei 实测 20:59「create: 参数为空 requester=null」）→ 订单放行原版不拆批。
     * level 从 grid 的 pivot 节点拿。
     */
    public static BatchedCraftingOrder createFromGrid(ICraftingPlan badPlan,
                                                      IGrid grid,
                                                      IActionSource source) {
        if (badPlan == null || grid == null) {
            return null;
        }
        ServerLevel level = null;
        try {
            var pivot = grid.getPivot();
            if (pivot != null) {
                level = pivot.getLevel();
            }
        } catch (RuntimeException ignored) {
        }
        if (level == null) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromGrid: 无法获取 level（pivot 无效）");
            return null;
        }
        var finalOutput = badPlan.finalOutput();
        if (finalOutput == null || finalOutput.what() == null || finalOutput.amount() <= 0) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromGrid: finalOutput 无效");
            return null;
        }
        long perBatch;
        try {
            perBatch = RequirementCalculator.maxSafeBatch(
                    grid, finalOutput.what(), finalOutput.amount(), OVERFLOW_THRESHOLD);
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromGrid: maxSafeBatch 异常 what={} amount={} err={}",
                    finalOutput.what(), finalOutput.amount(), e.toString());
            return null;
        }
        if (perBatch >= finalOutput.amount()) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromGrid: perBatch>=amount 无法拆批 what={} amount={} perBatch={}",
                    finalOutput.what(), finalOutput.amount(), perBatch);
            return null;
        }
        long batchCount = computeBatchCount(finalOutput.amount(), perBatch);
        if (batchCount <= 1 || batchCount > MAX_BATCH_COUNT) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromGrid: 批数异常 what={} amount={} perBatch={} 批数={}",
                    finalOutput.what(), finalOutput.amount(), perBatch, batchCount);
            return null;
        }
        List<Long> batches = splitBatches(finalOutput.amount(), perBatch);
        if (batches.size() <= 1) {
            return null;
        }
        var order = new BatchedCraftingOrder(java.util.UUID.randomUUID(), level, grid, grid.getPivot(), finalOutput.what(),
                finalOutput.amount(), null, source, batches);
        order.anchor = findAnchor(grid);
        return order;
    }

    /**
     * 从上下文创建分批订单（2026-08-21 替代 createFromDeferred：
     * 模拟拦截不再返回 DeferredCraftingPlan（GTL 界面 mixin 强转 CraftingPlan 崩溃），
     * 改为返回真 CraftingPlan + IdentityHashMap 上下文，提交时用上下文拆批）。
     */
    public static BatchedCraftingOrder createFromContext(ICraftingPlan plan,
                                                         IGrid grid,
                                                         ServerLevel level,
                                                         IGridNode simNode,
                                                         long total,
                                                         long perBatch,
                                                         ICraftingRequester requester,
                                                         IActionSource source) {
        if (plan == null || grid == null || level == null) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromContext: plan={} grid={} level={} 无法创建",
                    plan, grid, level);
            return null;
        }
        if (total <= 0 || perBatch <= 0 || perBatch >= total) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromContext: 无法拆批 total={} perBatch={}",
                    total, perBatch);
            return null;
        }

        long batchCount = computeBatchCount(total, perBatch);
        if (batchCount <= 1 || batchCount > MAX_BATCH_COUNT) {
            com.ae2addon.AE2Addon.LOGGER.warn(
                    "[ae2addon] createFromContext: 批次数量异常 total={} perBatch={} 批数={}",
                    total, perBatch, batchCount);
            return null;
        }
        List<Long> batches = splitBatches(total, perBatch);
        if (batches.size() <= 1) {
            return null;
        }

        var order = new BatchedCraftingOrder(java.util.UUID.randomUUID(), level, grid, simNode,
                plan.finalOutput().what(), total, requester, source, batches);
        order.anchor = findAnchor(grid);
        return order;
    }

    /** 订单所在维度未必是 CPU 所在维度。优先使用带持久化身份的集成 CPU。 */
    private static Anchor findAnchor(IGrid grid) {
        Anchor ordinary = null;
        for (var cpu : grid.getCraftingService().getCpus()) {
            if (!(cpu instanceof CraftingCPUCluster cluster) || cluster.isDestroyed()) continue;
            var node = cluster.getNode();
            if (node == null || node.getGrid() != grid
                    || !(node.getOwner() instanceof CraftingBlockEntity be) || be.isRemoved()) continue;
            if (be instanceof IntegratedCPUBE core && core.isFormed()) {
                return new Anchor(node.getLevel().dimension(), be.getBlockPos(), core.getAnchorId(), true);
            }
            if (!(be instanceof IntegratedCPUBE) && ordinary == null) {
                ordinary = new Anchor(node.getLevel().dimension(), be.getBlockPos(), null, false);
            }
        }
        return ordinary;
    }

    /**
     * 队列 tick 推进（服务端线程，不阻塞）：维护批次窗口——
     * 模拟完成→提交→等完成→补新批，保持 MAX_CONCURRENT 个并行。
     *
     * @return true = 订单仍在进行中；false = 订单已结束
     */
    public boolean tick() {
        switch (status) {
            case QUEUED -> {
                if (grid == null && !tryBindGrid()) return true;
                if (anchor == null) anchor = findAnchor(grid);
                status = Status.RUNNING;
                if (pendingReattach.isEmpty()) fillWindow();
                return status == Status.RUNNING;
            }
            case RUNNING -> {
                long nowTick = level.getGameTime();
                if (!pendingReattach.isEmpty() && nowTick >= nextRetryTick) {
                    reattachRunningBatches();
                    if (!pendingReattach.isEmpty()) nextRetryTick = nowTick + 20;
                }
                // 退避只暂停新提交，不能跳过下面的完成和取消检查。
                for (BatchProgress batch : running) {
                    if (nowTick < nextRetryTick || !pendingReattach.isEmpty()) break;
                    if (batch.waitingTemplate) {
                        ICraftingPlan template = simulatedPlans.get(batch.amount);
                        if (template != null) {
                            batch.waitingTemplate = false;
                            batch.pendingSimulation = CompletableFuture.completedFuture(template);
                        }
                        continue;
                    }
                    if (batch.pendingSimulation != null && batch.pendingSimulation.isDone()) {
                        Future<ICraftingPlan> done = batch.pendingSimulation;
                        batch.pendingSimulation = null;
                        ICraftingPlan plan;
                        try {
                            plan = done.get();
                        } catch (Exception e) {
                            com.ae2addon.AE2Addon.LOGGER.error(
                                    "[ae2addon] 分批模拟异常 what={}", what, e);
                            failAll();
                            return false;
                        }
                        if (plan == null || plan.simulation()) {
                            com.ae2addon.AE2Addon.LOGGER.warn(
                                    "[ae2addon] 分批模拟缺料/无效 what={} plan={}",
                                    what, plan);
                            ChatLog.err(level, null,
                                    "批次缺少材料或模拟无效，订单已取消（见日志）");
                            failAll();
                            return false;
                        }
                        // 模拟复用：首次模拟结果入缓存；同量批次深拷贝后提交（不提交缓存本体，
                        // 防任何 mixin 拿 plan 做身份判断/修改时炸——8/17 教训）
                        ICraftingPlan cached = simulatedPlans.get(batch.amount);
                        if (cached == null) {
                            cached = plan;
                            simulatedPlans.put(batch.amount, cached);
                            simulatingAmounts.remove(batch.amount);
                        }
                        plan = copyPlan(cached);
                        // requester 为 null（玩家终端提交）时用虚拟请求方换取真实 link
                        ICraftingRequester effectiveRequester;
                        if (requester != null) {
                            effectiveRequester = requester;
                        } else {
                            if (fallbackRequester == null) {
                                fallbackRequester = new BatchedRequester(simNode, source);
                            }
                            effectiveRequester = fallbackRequester;
                        }
                        ICraftingSubmitResult result = BatchedCraftingQueue.submitBypass(
                                grid, plan, effectiveRequester, source);
                        if (result == null || !result.successful()) {
                            if (result != null && result.errorCode() != null && switch (result.errorCode()) {
                                case NO_SUITABLE_CPU_FOUND, NO_CPU_FOUND, CPU_BUSY -> true;
                                default -> false;
                            }) {
                                busyBackoffTicks = (busyBackoffTicks <= 0) ? 20 : Math.min(200, busyBackoffTicks * 2);
                                nextRetryTick = nowTick + busyBackoffTicks;
                                batch.pendingSimulation = CompletableFuture.completedFuture(plan);

                                if (hasActiveLink()) {
                                    // 仍有活跃批次正在执行，不累计 6000 tick 空转超时
                                    busySinceTick = Long.MIN_VALUE;
                                } else {
                                    if (busySinceTick == Long.MIN_VALUE) {
                                        busySinceTick = nowTick;
                                    }
                                    long busyTicks = nowTick - busySinceTick;
                                    if (lastBusyLogTick == Long.MIN_VALUE || nowTick - lastBusyLogTick >= 200) {
                                        lastBusyLogTick = nowTick;
                                        com.ae2addon.AE2Addon.LOGGER.info(
                                                "[ae2addon] 批次提交 CPU 忙，退避 {}t 后重试 id={} what={} 进度={}/{} 持续={}s",
                                                busyBackoffTicks, orderId, what, completedCount, batchAmounts.size(), busyTicks / 20);
                                    }
                                    if (busyTicks > 6000) {
                                        com.ae2addon.AE2Addon.LOGGER.warn(
                                                "[ae2addon] 无活跃批次且 CPU 持续忙超 5 分钟，订单取消 id={} what={}", orderId, what);
                                        ChatLog.err(level, null, "CPU 持续忙超过 5 分钟，巨型订单已取消");
                                        failAll();
                                        return false;
                                    }
                                }
                                break; // 本 tick 不再继续尝试其余等待批次
                            }
                            com.ae2addon.AE2Addon.LOGGER.warn(
                                    "[ae2addon] 分批提交失败: what={} 错误码={} 详情={}",
                                    what,
                                    result == null ? "null" : result.errorCode(),
                                    result == null ? "null" : result.errorDetail());
                            ChatLog.err(level, null,
                                    "批次提交失败，订单已取消");
                            failAll();
                            return false;
                        }
                        batch.link = result.link();
                        if (batch.link == null) {
                            com.ae2addon.AE2Addon.LOGGER.error("巨型订单 {} 提交后缺少请求链路，停止继续派发", orderId);
                            failAll();
                            return false;
                        }
                        if (effectiveRequester instanceof BatchedRequester br) br.trackLink(batch.link);
                        progressChanged = true;
                        resetBusyBackoff();
                        if (CraftingCompat.debugLogs) {
                            com.ae2addon.AE2Addon.LOGGER.info(
                                    "[ae2addon] 批次已提交 what={} 进度={}/{}+{}",
                                    what, completedCount, batchAmounts.size(),
                                    running.size());
                        }
                    }
                }

                // 2. 清理完成的批次；检查取消
                Iterator<BatchProgress> iterator = running.iterator();
                while (iterator.hasNext()) {
                    BatchProgress batch = iterator.next();
                    if (batch.link == null) {
                        continue;
                    }
                    if (batch.link.isCanceled()) {
                        com.ae2addon.AE2Addon.LOGGER.warn(
                                "[ae2addon][debug] 批次link被取消触发订单取消 craftId={} what={}",
                                batch.link.getCraftingID(), what);
                        cancelAll();
                        return false;
                    }
                    if (batch.link.isDone()) {
                        if (fallbackRequester != null) {
                            fallbackRequester.untrackLink(batch.link);
                        }
                        completed.set(batch.index);
                        completedCount++;
                        progressChanged = true;
                        iterator.remove();
                        resetBusyBackoff();
                        if (CraftingCompat.debugLogs) {
                            com.ae2addon.AE2Addon.LOGGER.info(
                                    "[ae2addon] 批次完成 what={} 进度={}/{}",
                                    what, completedCount, batchAmounts.size());
                        }
                    }
                }

                // 3. 补新批，保持并行度
                if (pendingReattach.isEmpty()) fillWindow();

                // 4. 全部完成？
                if (completedCount == batchAmounts.size() && running.isEmpty()) {
                    markDone();
                    return false;
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * 补充批次窗口：保持 MAX_CONCURRENT 个进行中（含模拟中），一次性全发。
     * 2026-08-22 恢复全发：beginCraftingCalculation 是异步提交到 CRAFTING_POOL 的
     * （已反编译确认），全发不卡主线程；限流反而让批次建立变慢
     * （sensei 实测 16:51「批次建立慢，一瞬间全部建立更好」）。
     */
    private void fillWindow() {
        while (status == Status.RUNNING
                && running.size() < MAX_CONCURRENT
                && nextBatchIndex < batchAmounts.size()) {
            int index = nextBatchIndex++;
            if (completed.get(index) || restoredIndices.get(index)) continue;
            BatchProgress batch = new BatchProgress(index, batchAmounts.get(index));
            if (!startSimulation(batch)) {
                failAll();
                return;
            }
            running.add(batch);
        }
    }

    private boolean hasActiveLink() {
        for (BatchProgress b : running) {
            if (b.link != null && !b.link.isDone() && !b.link.isCanceled()) {
                return true;
            }
        }
        return false;
    }

    private void resetBusyBackoff() {
        busySinceTick = Long.MIN_VALUE;
        busyBackoffTicks = 0;
        nextRetryTick = Long.MIN_VALUE;
        lastBusyLogTick = Long.MIN_VALUE;
    }

    private boolean tryBindGrid() {
        if (anchor == null) return false;
        var targetLevel = level.getServer().getLevel(anchor.dimension());
        if (targetLevel == null || !targetLevel.hasChunkAt(anchor.pos())
                || !(targetLevel.getBlockEntity(anchor.pos()) instanceof CraftingBlockEntity be)
                || be.isRemoved() || be.getCluster() == null || !be.isFormed()) return false;
        if (be instanceof IntegratedCPUBE core) {
            if (!anchor.integrated() || (anchor.coreId() != null && !anchor.coreId().equals(core.getAnchorId()))) {
                return false;
            }
        } else if (anchor.integrated()) {
            return false;
        }
        var node = be.getMainNode().getNode();
        if (node == null || !node.isActive() || node.getGrid() == null) return false;
        grid = node.getGrid();
        simNode = node;
        return true;
    }

    /**
     * 只接回原网格已有的任务。CPU 尚未加载时保留快照，不能假定任务丢失并重新扣料。
     * AE2 自行恢复机器请求端，而玩家下单使用的虚拟请求端由这里补回。
     */
    private void reattachRunningBatches() {
        if (!(grid.getCraftingService() instanceof appeng.me.service.CraftingService service)
                || !(service instanceof com.ae2addon.api.IntegratedCraftingServiceBridge bridge)) return;
        var available = new HashSet<java.util.UUID>();
        for (var cpu : service.getCpus()) {
            if (cpu instanceof CraftingCPUCluster cluster && cluster.getGrid() == grid) {
                var link = cluster.craftingLogic.getLastLink();
                if (link != null) available.add(link.getCraftingID());
            }
        }
        var it = pendingReattach.iterator();
        while (it.hasNext()) {
            var saved = it.next();
            if (!available.contains(saved.craftId())) continue;
            var request = bridge.ae2addon$requestLink(saved.craftId());
            if (request == null) {
                if (fallbackRequester == null) fallbackRequester = new BatchedRequester(simNode, source);
                request = new appeng.crafting.CraftingLink(saved.link(), fallbackRequester);
                service.addLink(request);
                fallbackRequester.trackLink(request);
            }
            var progress = new BatchProgress(saved.index(), batchAmounts.get(saved.index()));
            progress.link = request;
            running.add(progress);
            it.remove();
        }
    }

    /**
     * 发起批次模拟（异步）。返回 false 表示发起失败。
     * <p>
     * 2026-08-22 模拟复用：同量批次已有缓存计划时不再调 beginCraftingCalculation
     * （AE2 模拟同步执行，是巨型订单最大单帧开销），直接返回已完成 Future，
     * 提交时由调用方深拷贝缓存计划。
     */
    private boolean startSimulation(BatchProgress batch) {
        ICraftingPlan cached = simulatedPlans.get(batch.amount);
        if (cached != null) {
            batch.pendingSimulation = CompletableFuture.completedFuture(cached);
            return true;
        }
        // 同量批次已有真实模拟在跑 → 等模板（2026-08-22：避免全发模式下
        // 几百个真实模拟把 CRAFTING_POOL 串行堵死）
        if (!simulatingAmounts.add(batch.amount)) {
            batch.waitingTemplate = true;
            batch.pendingSimulation = null;
            return true;
        }
        try {
            // 2026-08-27 方案2：批次模拟不再走原版 beginCraftingCalculation
            // （long 累加在 999999×999999×batch 中间溢出 → 损坏计划 → 批次全失败），
            // 改用 BigInteger 估算直接构造真计划（simulation=false），永不溢出。
            // 模拟复用缓存逻辑不变（同量批次深拷贝提交）。
            ICraftingPlan plan = RequirementCalculator.buildBatchPlan(
                    grid, what, batch.amount);
            if (plan == null) {
                com.ae2addon.AE2Addon.LOGGER.error(
                        "[ae2addon] 发起批次模拟: 估算失败/截断 what={} amount={}",
                        what, batch.amount);
                return false;
            }
            batch.pendingSimulation = CompletableFuture.completedFuture(plan);
            return true;
        } catch (RuntimeException e) {
            com.ae2addon.AE2Addon.LOGGER.error(
                    "[ae2addon] 发起批次模拟异常 what={}", what, e);
            return false;
        }
    }

    /**
     * 深拷贝一个 ICraftingPlan（CraftingPlan 是 final record，不能直接复用实例，
     * 且任何 mixin 拿 plan 做身份判断/修改时共享实例会炸——8/17 教训）。
     * 只复制 KeyCounter 条目与 patternTimes 引用结构，成本极低。
     */
    private static ICraftingPlan copyPlan(ICraftingPlan source) {
        var used = new KeyCounter();
        for (var entry : source.usedItems()) {
            used.add(entry.getKey(), entry.getLongValue());
        }
        var emitted = new KeyCounter();
        for (var entry : source.emittedItems()) {
            emitted.add(entry.getKey(), entry.getLongValue());
        }
        var missing = new KeyCounter();
        for (var entry : source.missingItems()) {
            missing.add(entry.getKey(), entry.getLongValue());
        }
        return new CraftingPlan(source.finalOutput(), source.bytes(),
                source.simulation(), source.multiplePaths(),
                used, emitted, missing,
                new HashMap<>(source.patternTimes()));
    }

    private void failAll() {
        status = Status.FAILED;
        cancelRunning();
        com.ae2addon.AE2Addon.LOGGER.warn(
                "[ae2addon] 巨型订单失败 what={} 进度={}/{}",
                what, completedCount, batchAmounts.size());
    }

    private void cancelAll() {
        status = Status.CANCELLED;
        cancelRunning();
        com.ae2addon.AE2Addon.LOGGER.warn(
                "[ae2addon] 巨型订单被取消 what={} 进度={}/{}",
                what, completedCount, batchAmounts.size());
    }

    /** 外部（订单面板）取消整个订单：取消所有进行中批次并终止后续批次 */
    public void cancelOrder() {
        if (CraftingCompat.debugLogs) {
            com.ae2addon.AE2Addon.LOGGER.info(
                    "[ae2addon][debug] 订单面板取消请求 what={} 进度={}/{}",
                    what, completedCount, batchAmounts.size());
        }
        cancelAll();
        ChatLog.warn(level, null,
                "巨型订单已取消（" + what + " " + completedCount
                        + "/" + batchAmounts.size() + " 批）");
    }

    private void cancelRunning() {
        for (BatchProgress batch : running) {
            if (batch.link != null) {
                if (fallbackRequester != null) {
                    fallbackRequester.untrackLink(batch.link);
                }
                if (!batch.link.isDone() && !batch.link.isCanceled()) {
                    try {
                        batch.link.cancel();
                    } catch (RuntimeException ignored) {
                        // 链接已失效
                    }
                }
            }
        }
        running.clear();
    }

    public void markDone() {
        status = Status.DONE;
        com.ae2addon.AE2Addon.LOGGER.info(
                "[ae2addon] 巨型订单完成 what={} total={} 批次={}",
                what, totalAmount, batchAmounts.size());
    }

    public Status getStatus() {
        return status;
    }

    public int getBatchCount() {
        return batchAmounts.size();
    }

    public int getCurrentBatchIndex() {
        return Math.min(completedCount + 1, batchAmounts.size());
    }

    public int getCompletedCount() {
        return completedCount;
    }

    public AEKey getWhat() {
        return what;
    }

    public long getTotalAmount() {
        return totalAmount;
    }

    public ServerLevel getLevel() {
        return level;
    }
}
