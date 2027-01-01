package com.ae2addon.crafting;

import appeng.api.config.Actionable;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import com.google.common.collect.ImmutableSet;

import java.util.ArrayList;
import java.util.List;

/**
 * 虚拟请求方：当原 requester 为 null（玩家终端提交时 requestingMachine 为 null）
 * 时，用它充当提交方，让原版 trySubmitJob 创建真实的 requester link——
 * 否则原版返回 successful(null)，队列无法跟踪批次完成/取消。
 * <p>
 * insertCraftedItems 必须返回 0：AE2 19 的 CraftingCpuLogic.insert 把返回值
 * 当作「请求方已自行收走的量」，只把剩余量插入 ME 网络。返回 amount 会导致
 * AE2 认为产物已全部被收走而丢弃 100% 最终产物。
 */
public final class BatchedRequester implements ICraftingRequester {

    private final IGridNode node;
    private final IActionSource source;
    private final List<ICraftingLink> links = new ArrayList<>();

    public BatchedRequester(IGridNode node, IActionSource source) {
        this.node = node;
        this.source = source;
    }

    @Override
    public ImmutableSet<ICraftingLink> getRequestedJobs() {
        synchronized (links) {
            return ImmutableSet.copyOf(links);
        }
    }

    @Override
    public long insertCraftedItems(ICraftingLink link, AEKey what, long amount, Actionable mode) {
        // 返回 0：不截留产物，全部交由 AE2 插入 ME 网络存储
        return 0L;
    }

    @Override
    public void jobStateChange(ICraftingLink link) {
        if (link != null && (link.isDone() || link.isCanceled())) {
            untrackLink(link);
        }
    }

    public void trackLink(ICraftingLink link) {
        if (link != null) {
            synchronized (links) {
                links.add(link);
            }
        }
    }

    public void untrackLink(ICraftingLink link) {
        if (link != null) {
            synchronized (links) {
                links.remove(link);
            }
        }
    }

    @Override
    public IGridNode getActionableNode() {
        return node;
    }
}
