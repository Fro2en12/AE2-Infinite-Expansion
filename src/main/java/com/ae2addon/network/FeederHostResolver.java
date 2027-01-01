package com.ae2addon.network;

import appeng.api.parts.IPartHost;
import appeng.api.parts.SelectedPart;
import com.ae2addon.block.FeederHost;
import com.ae2addon.block.InfiniteInterfaceBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 供料站宿主定位：支持按 hitLocation 精确命中 CableBus 上的特定部件，
 * 避免一根线缆贴多个面板时总是命中首个部件或劫持其他 mod 部件的右键操作。
 */
public final class FeederHostResolver {

    private FeederHostResolver() {
    }

    @Nullable
    public static FeederHost resolve(Level level, BlockPos pos) {
        return resolve(level, pos, null);
    }

    @Nullable
    public static FeederHost resolve(Level level, BlockPos pos, @Nullable Vec3 hitLocation) {
        if (level == null) {
            return null;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof FeederHost fh) {
            return fh;
        }
        if (be instanceof IPartHost host) {
            if (hitLocation != null) {
                SelectedPart selected = host.selectPartWorld(hitLocation);
                if (selected != null && selected.part instanceof FeederHost fh) {
                    return fh;
                }
                return null;
            }
            for (Direction d : Direction.values()) {
                var part = host.getPart(d);
                if (part instanceof FeederHost fh) {
                    return fh;
                }
            }
        }
        return null;
    }

    @Nullable
    public static InfiniteInterfaceBE resolveBE(Level level, BlockPos pos) {
        if (level == null) {
            return null;
        }
        BlockEntity be = level.getBlockEntity(pos);
        return be instanceof InfiniteInterfaceBE b ? b : null;
    }
}
