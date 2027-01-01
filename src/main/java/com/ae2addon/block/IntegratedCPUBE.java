package com.ae2addon.block;

import appeng.api.networking.IGridNode;
import appeng.api.util.AECableType;
import appeng.blockentity.crafting.CraftingBlockEntity;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import com.ae2addon.api.IntegratedCraftingServiceBridge;
import com.ae2addon.init.ModBlockEntities;
import com.ae2addon.mixin.CraftingCPUClusterAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 集成型 CPU 方块实体。
 * <p>
 * 多方块 3×5×3 成型后：
 * - 始终提供无限合成存储（Long.MAX_VALUE，单核心方块不溢出；
 *   若簇内混入其他贡献存储的方块会相加溢出，请勿混用）
 * - 如果结构内包含无限并行处理器，额外提供拉满并行（Integer.MAX_VALUE−1 账面值，
 *   真实执行由 CraftingCpuLogicMixin 的时间片限流）
 * - 未成型时返回 0，使其无法接入 AE 网络
 * <p>
 * 教训（2026-07-10 + 2026-08-06 + 2026-08-10）：
 * - Long.MAX_VALUE → CraftingCPUCluster.addBlockEntity 里 storage += bytes 会溢出为负 → 存不下材料（多个贡献方块相加时）
 * - Integer.MAX_VALUE → tickCraftingLogic 里 getCoProcessors()+1 溢出为负 → ops<=0 → CPU 永不执行（故用 MAX_VALUE−1）
 * - 高线程数 → 单 tick 循环爆炸 → 时间片限流（2026-08-10，参考 OmniSequence-Transfinite）
 */
public class IntegratedCPUBE extends CraftingBlockEntity {

    private boolean formed = false;
    private boolean hasCoProcessing = false;

    /**
     * 虚拟 CPU lane（量子分裂线程）：主簇忙时，新任务自动分配到空闲 lane，
     * 多个订单并行执行。思路来自 OmniSequence-Transfinite 的 Omni-Computation Core。
     */
    private final List<CraftingCPUCluster> virtualCpus = new ArrayList<>();

    // 只保存在世界 NBT。拆除后放回同一位置的另一个核心不能继承旧订单。
    private java.util.UUID anchorId = java.util.UUID.randomUUID();
    private final List<CompoundTag> pendingVirtualCpuTags = new ArrayList<>();
    private boolean restoreFailed;
    private boolean needsAnchorSave;

    public java.util.UUID getAnchorId() {
        return anchorId;
    }
    /**
     * 常驻空闲 lane 数（2026-08-22：1 → 16；2026-08-27：config idleLaneTarget 可配）。
     * 主簇忙时一个 tick 内 burst 建满，让巨型订单批次立即并行——原来 1 lane/tick
     * 串行建立（每批占掉 lane 后下 tick 才补 1 个），sensei 实测「线程创建速度
     * 1线程/t」批次推进极慢。主簇空闲时回收全部空闲 lane，不空转。
     */
    private static volatile int IDLE_LANE_TARGET = 16;

    /** 配置热加载时由 AE2AddonConfig 调用（更新空闲 lane 池大小）。 */
    public static void applyConfig() {
        IDLE_LANE_TARGET = com.ae2addon.config.AE2AddonConfig.idleLaneTarget();
    }

    public IntegratedCPUBE(BlockPos pos, BlockState state) {
        super(ModBlockEntities.INTEGRATED_CPU.get(), pos, state);
    }

    @Override
    public void onReady() {
        super.onReady();
        if (needsAnchorSave && !isClientSide()) {
            needsAnchorSave = false;
            setChanged();
        }
        IntegratedCPURegistry.register(this);
    }

    @Override
    public void onChunkUnloaded() {
        IntegratedCPURegistry.unregister(this);
        super.onChunkUnloaded();
    }

    @Override
    public void setRemoved() {
        IntegratedCPURegistry.unregister(this);
        super.setRemoved();
    }

    public void setFormed(boolean formed) {
        this.formed = formed;
        if (this.level != null && !this.level.isClientSide) {
            this.onGridConnectableSidesChanged();
            this.updateMultiBlock(this.worldPosition);
            this.updateSubType(true);
            this.level.invalidateCapabilities(this.worldPosition);
            this.level.updateNeighborsAt(this.worldPosition, this.getBlockState().getBlock());
            this.markForUpdate();
        }
        if (formed) {
            ensureOneIdleCpu();
        }
        setChanged();
    }

    @Override
    public boolean isFormed() {
        if (isClientSide()) {
            return this.formed || (getBlockState().hasProperty(
                    appeng.block.crafting.AbstractCraftingUnitBlock.FORMED)
                    && getBlockState().getValue(
                            appeng.block.crafting.AbstractCraftingUnitBlock.FORMED));
        }
        return this.formed;
    }

    /**
     * 在结构检测时设置是否包含无限并行处理器。
     */
    public void setHasCoProcessing(boolean has) {
        this.hasCoProcessing = has;
        setChanged();
    }

    public boolean hasCoProcessing() {
        return hasCoProcessing;
    }

    @Override
    public long getStorageBytes() {
        // 未成型 → 不贡献存储，无法接入网络
        // config cpuDisplayBytes（默认 Long.MAX_VALUE）：无限存储显示。
        // 单个核心方块相加不会溢出；若同簇混入其他贡献存储的
        // CraftingBlockEntity 会溢出为负（历史教训）。真实存储无限。
        return formed ? com.ae2addon.config.AE2AddonConfig.cpuDisplayBytes() : 0;
    }

    /**
     * 只有成型且包含并行处理器时才有线程。
     * Integer.MAX_VALUE−1：拉满账面并行度（AE2 内部 +1 后恰好 Integer.MAX_VALUE，不溢出）。
     * CraftingCpuLogicMixin 的时间片限流接管真实执行，线程数只是好看的数字，
     * 单 tick 实际只跑预算内的工作量，不会爆炸。
     * <p>
     * 兼容性保险（2026-08-21）：限流 mixin 注入被其他 mod（gtlcore/gtocore 等）
     * 干扰或 AE2 版本不兼容时，{@link com.ae2addon.mixin.CraftingCpuLogicMixin#ae2addon$isTimeSliceActive()}
     * 为 false → 回退保守线程数（16），避免无时间片保护的高线程单 tick 循环爆炸。
     */
    @Override
    public int getAcceleratorThreads() {
        // 返回安全值（<= 16）：避免触发 AE2 或其他模组（extendedae_plus/bigger_ae2）的上限异常。
        // 真实配置线程数由 CraftingCPUClusterMixin 在 addBlockEntity 返回后写入。
        return (formed && hasCoProcessing) ? 1 : 0;
    }

    public int getConfiguredAcceleratorThreads() {
        if (!formed || !hasCoProcessing) {
            return 0;
        }
        if (!com.ae2addon.crafting.CraftingCompat.timeSliceActive) {
            return 16;
        }
        return com.ae2addon.config.AE2AddonConfig.cpuDisplayThreads();
    }

    /**
     * 所有 CPU lane（主簇 + 虚拟 lane）。
     */
    public List<CraftingCPUCluster> allCpus() {
        var result = new ArrayList<CraftingCPUCluster>(virtualCpus.size() + 1);
        var primary = getCluster();
        if (primary != null && !primary.isDestroyed()) {
            result.add(primary);
        }
        for (var cpu : virtualCpus) {
            if (!cpu.isDestroyed()) {
                result.add(cpu);
            }
        }
        return result;
    }

    /**
     * 创建虚拟 CPU lane（挂在本方块的网格节点上）。
     */
    private CraftingCPUCluster createVirtualCpu() {
        var cpu = new CraftingCPUCluster(worldPosition, worldPosition);
        var accessor = (CraftingCPUClusterAccessor) (Object) cpu;
        accessor.ae2addon$addBlockEntity(this);
        accessor.ae2addon$finishCluster();
        virtualCpus.add(cpu);
        return cpu;
    }

    /**
     * 每 tick lane 维护（2026-08-22）：确保空闲 lane 存在并注册进 CraftingService。
     * 由 CraftingCpuLogicMixin.beginDispatchBudget（tickCraftingLogic HEAD，每 tick
     * 对每个已注册簇触发）调用——updateCPUClusters 是事件驱动（updateList 脏标记），
     * 稳态运行时不触发，靠它建 lane 会饿死（sensei 实测：主簇忙时线程1不出现）。
     */
    public void refreshLanes() {
        if (!formed || getCluster() == null) {
            return;
        }
        ensureOneIdleCpu();
        var bridge = ae2addon$craftingBridge();
        if (bridge == null) {
            return;
        }
        for (var cpu : allCpus()) {
            if (!cpu.isDestroyed() && cpu.isActive()) {
                bridge.ae2addon$registerCpu(cpu);
            }
        }
    }

    /**
     * 保证常驻线程数（IDLE_LANE_TARGET 个 lane，含主簇），并回收多余空闲。
     */
    public void ensureOneIdleCpu() {
        if (!formed || getCluster() == null) {
            return;
        }
        restorePendingVirtualCpus();
        if (!getCluster().isBusy()) {
            // 主簇空闲：清空空闲虚拟 lane（只留主簇），避免 16 个空转
            reapIdleLanes(0);
            return;
        }
        // 主簇忙：确保 IDLE_LANE_TARGET 个空闲 lane（一个 tick 内 burst 建满）
        int idleCount = 0;
        for (var cpu : virtualCpus) {
            if (isAvailable(cpu)) {
                idleCount++;
            }
        }
        while (idleCount < IDLE_LANE_TARGET) {
            createVirtualCpu();
            idleCount++;
        }
        // 回收超标空闲（任务完成留下的多余 lane）
        reapIdleLanes(IDLE_LANE_TARGET);
    }

    /** 回收空闲虚拟 lane，保留前 keepIdle 个空闲（按列表顺序）。
     *  2026-08-27：增加对「isBusy 假阳性」lane 的强制回收——批次 link 取消后
     *  AE2 job 清理可能延迟/丢失，cluster.isBusy() 永久 true → lane 泄漏
     *  （sensei 实测：恢复订单取消后 lane 累积到 64+ 个）。
     *  通过公开 API getLastLink().isCanceled() 判断任务已取消 → 强制 cancelJob 后回收。 */
    private void reapIdleLanes(int keepIdle) {
        var bridge = ae2addon$craftingBridge();
        int idleKept = 0;
        Iterator<CraftingCPUCluster> iterator = virtualCpus.iterator();
        while (iterator.hasNext()) {
            var cpu = iterator.next();
            if (cpu.isDestroyed()) {
                iterator.remove();
                if (bridge != null) {
                    bridge.ae2addon$unregisterCpu(cpu);
                }
                continue;
            }
            // 退料未完成的线程仍须参与 AE2 的 storeItems，不能回收。
            if (!cpu.isBusy() && !cpu.craftingLogic.getInventory().list.isEmpty()) continue;
            if (!cpu.isBusy()) {
                if (idleKept < keepIdle) {
                    idleKept++;
                    continue;
                }
                iterator.remove();
                if (bridge != null) {
                    bridge.ae2addon$unregisterCpu(cpu);
                }
                continue;
            }
            // isBusy 但底层任务已取消（link canceled）：强制清理后回收，防泄漏
            try {
                var link = cpu.craftingLogic.getLastLink();
                if (link != null && link.isCanceled()) {
                    cpu.cancelJob();
                    // 退料可能受网络空间限制，下一轮确认库存为空后再回收。
                }
            } catch (RuntimeException ignored) {
                // 反射/状态读取失败：保留 lane，下轮再试
            }
        }
    }

    /**
     * 按需创建 lane 并立即注册（2026-08-22：批次无空闲 CPU 时调用，
     * 每批一个 lane 全并行——「int 级别」并行度，但按需创建不会像
     * IDLE_LANE_TARGET=Integer.MAX_VALUE 那样无界建到 OOM）。
     * 已有空闲 lane 时直接返回（不新建）。
     */
    public CraftingCPUCluster createAndRegisterLane() {
        var cpu = getOrCreateIdleCpu();
        if (cpu != null && !cpu.isDestroyed() && cpu.isActive()) {
            var bridge = ae2addon$craftingBridge();
            if (bridge != null) {
                bridge.ae2addon$registerCpu(cpu);
            }
            return cpu;
        }
        return null;
    }

    /**
     * 获取空闲 lane；没有则创建。
     */
    public CraftingCPUCluster getOrCreateIdleCpu() {
        if (!formed || getCluster() == null) {
            return null;
        }
        for (var cpu : allCpus()) {
            if (isAvailable(cpu)) {
                return cpu;
            }
        }
        return createVirtualCpu();
    }

    /**
     * 虚拟 CPU lane 手动移除（2026-08-22 起不再由 done() 自动调用——
     * 改为常驻空闲 lane，由 {@link #ensureOneIdleCpu} 的回收逻辑在
     * 主簇空闲时清理）。保留供手动管理/未来使用。
     * <p>
     * 从 lane 列表移除，并从 CraftingService 的 craftingCPUClusters 集合剔除，
     * 界面线程列表立即消失。主簇（cpu == getCluster()）不隐藏。
     */
    public void removeVirtualCpu(CraftingCPUCluster cpu) {
        if (cpu == null || cpu == getCluster()) {
            return;
        }
        virtualCpus.remove(cpu);
        var bridge = ae2addon$craftingBridge();
        if (bridge != null) {
            bridge.ae2addon$unregisterCpu(cpu);
        }
    }

    /**
     * 从 AE 网格拿到 CraftingService 桥接（用于注册/注销虚拟 lane）。
     * 网格不可用时返回 null（下次 refresh 会重建集合）。
     */
    private IntegratedCraftingServiceBridge ae2addon$craftingBridge() {
        try {
            var node = getMainNode().getNode();
            if (node != null && node.getGrid() != null
                    && node.getGrid().getCraftingService()
                            instanceof IntegratedCraftingServiceBridge bridge) {
                return bridge;
            }
        } catch (RuntimeException ignored) {
            // 网格未就绪
        }
        return null;
    }

    public int getCpuLaneCount() {
        return allCpus().size();
    }

    public int getActiveJobCount() {
        int active = 0;
        for (var cpu : allCpus()) {
            if (cpu.isBusy()) {
                active++;
            }
        }
        return active;
    }

    // ── AE 网格控制：未成型时不暴露给 AE 网络 ──

    @Nullable
    @Override
    public IGridNode getGridNode(Direction dir) {
        if (!formed) return null;
        return super.getGridNode(dir);
    }

    @Override
    public AECableType getCableConnectionType(Direction dir) {
        return isFormed() ? super.getCableConnectionType(dir) : AECableType.NONE;
    }

    @Override
    protected void writeToStream(net.minecraft.network.RegistryFriendlyByteBuf data) {
        super.writeToStream(data);
        data.writeBoolean(this.formed);
        data.writeBoolean(this.hasCoProcessing);
    }

    @Override
    protected boolean readFromStream(net.minecraft.network.RegistryFriendlyByteBuf data) {
        boolean changed = super.readFromStream(data);
        boolean newFormed = data.readBoolean();
        boolean newHasCo = data.readBoolean();
        if (this.formed != newFormed || this.hasCoProcessing != newHasCo) {
            this.formed = newFormed;
            this.hasCoProcessing = newHasCo;
            changed = true;
        }
        return changed;
    }

    private static boolean isAvailable(CraftingCPUCluster cpu) {
        return !cpu.isDestroyed() && !cpu.isBusy() && cpu.craftingLogic.getInventory().list.isEmpty();
    }

    // done() 会消费主簇的 previousState，因此等主簇构建完毕后才创建虚拟线程。
    private void restorePendingVirtualCpus() {
        if (pendingVirtualCpuTags.isEmpty() || restoreFailed || level == null || level.isClientSide
                || isRemoved() || getCluster() == null || getPreviousState() != null) return;
        var bridge = ae2addon$craftingBridge();
        if (bridge == null) return;
        var it = pendingVirtualCpuTags.iterator();
        while (it.hasNext()) {
            var saved = it.next();
            var cpu = createVirtualCpu();
            try {
                cpu.readFromNBT(saved.copy(), level.registryAccess());
                bridge.ae2addon$registerCpu(cpu);
                it.remove();
            } catch (RuntimeException ex) {
                bridge.ae2addon$unregisterCpu(cpu);
                virtualCpus.remove(cpu);
                restoreFailed = true;
                com.ae2addon.AE2Addon.LOGGER.error("虚拟 CPU 恢复失败，保留未读存档 {}", worldPosition, ex);
                return;
            }
        }
        setChanged();
    }

    @Override
    public void saveAdditional(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putUUID("anchorId", anchorId);
        tag.putBoolean("formed", formed);
        tag.putBoolean("hasCo", hasCoProcessing);
        net.minecraft.nbt.ListTag vcpuList = new net.minecraft.nbt.ListTag();
        for (CompoundTag pending : pendingVirtualCpuTags) {
            vcpuList.add(pending.copy());
        }
        for (CraftingCPUCluster cpu : virtualCpus) {
            if (cpu.isDestroyed()) {
                continue;
            }
            if (!cpu.isBusy() && cpu.craftingLogic.getInventory().list.isEmpty()) {
                continue;
            }
            CompoundTag cpuTag = new CompoundTag();
            cpu.writeToNBT(cpuTag, registries);
            vcpuList.add(cpuTag);
        }
        if (!vcpuList.isEmpty()) {
            tag.put("virtualCpus", vcpuList);
        }
    }

    @Override
    public void loadTag(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        super.loadTag(tag, registries);
        formed = tag.getBoolean("formed");
        hasCoProcessing = tag.getBoolean("hasCo");
        needsAnchorSave = !tag.hasUUID("anchorId");
        if (!needsAnchorSave) anchorId = tag.getUUID("anchorId");
        restoreFailed = false;
        pendingVirtualCpuTags.clear();
        if (tag.contains("virtualCpus", net.minecraft.nbt.Tag.TAG_LIST)) {
            var list = tag.getList("virtualCpus", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                pendingVirtualCpuTags.add(list.getCompound(i).copy());
            }
        }
    }

    // ── 1.21 组件钩子：把 formed/hasCo 摊成 CUSTOM_DATA 组件，供战利品表 copy_components 抄取 ──
    // 2026-09-20 本地恢复上游 copy_nbt 语义：
    // 1.20.1 的 integrated_cpu 战利品表用 minecraft:copy_nbt 把这两个布尔从方块实体抄进掉落物；
    // 1.21 的等效函数 minecraft:copy_components（source=block_entity）只读 BlockEntity.collectComponents()，
    // 而它 = this.components 加上本类的 collectImplicitComponents(builder)。原先没有覆写钩子 →
    // 抄到空 map → 拆掉再放 formed/hasCo 双双归零 → 方块完全不接网，必须重跑木棍成型仪式。
    // 键名与 saveAdditional/loadTag 保持一致，旧存档与旧掉落物都能读。
    // 范式同 vanilla DecoratedPotBlockEntity / BeehiveBlockEntity。
    //
    // 已知宽松点（与上游 copy_nbt 相同）：抄的是“当时是不是成型态”这个结论，
    // 放下时不再校验结构是否真实存在，因此会把成型态带到任何位置。

    @Override
    protected void collectImplicitComponents(DataComponentMap.Builder builder) {
        super.collectImplicitComponents(builder);
        var tag = new CompoundTag();
        tag.putBoolean("formed", formed);
        tag.putBoolean("hasCo", hasCoProcessing);
        builder.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Override
    protected void applyImplicitComponents(BlockEntity.DataComponentInput input) {
        super.applyImplicitComponents(input);
        var data = input.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        var tag = data.copyTag();
        formed = tag.getBoolean("formed");
        hasCoProcessing = tag.getBoolean("hasCo");
    }

    /**
     * BeehiveBlockEntity 同款：物品化（BlockEntity.saveToItem）时把这两个键从 BE 自身 NBT 里摘掉，
     * 避免与上面的 CUSTOM_DATA 组件两处重复——saveToItem 紧接着就会用 collectComponents() 补组件。
     * 世界存档走 saveAdditional，不经过这里，formed/hasCo 照常落盘。
     */
    @Override
    @SuppressWarnings("deprecation")
    public void removeComponentsFromTag(CompoundTag tag) {
        super.removeComponentsFromTag(tag);
        tag.remove("formed");
        tag.remove("hasCo");
    }
}
