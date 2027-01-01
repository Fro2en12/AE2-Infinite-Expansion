package com.ae2addon.mixin;

import appeng.api.networking.IGridNode;
import appeng.blockentity.crafting.CraftingBlockEntity;
import appeng.me.Grid;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.SetMultimap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Patches AE2's Grid machine lookups ONLY for {@link CraftingBlockEntity} so subclass
 * blocks (IntegratedCPUBE, AssemblerCoreBE) are recognized without paying O(N) overhead
 * on every unrelated AE2 machine query.
 */
@Mixin(value = Grid.class, remap = false, priority = 1200)
public class GridMixin {

    @Shadow(remap = false)
    private SetMultimap<Class<?>, IGridNode> machines;

    @SuppressWarnings("unchecked")
    @Inject(
            method = "getMachines(Ljava/lang/Class;)Ljava/util/Set;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false,
            require = 0
    )
    private <T> void ae2addon$getMachines(Class<T> clazz, CallbackInfoReturnable<Set<T>> cir) {
        if (clazz != CraftingBlockEntity.class) {
            return;
        }
        ImmutableSet.Builder<T> builder = ImmutableSet.builder();
        for (Class<?> key : this.machines.keySet()) {
            if (clazz.isAssignableFrom(key)) {
                for (IGridNode node : this.machines.get(key)) {
                    Object owner = node.getOwner();
                    if (clazz.isInstance(owner)) {
                        builder.add((T) owner);
                    }
                }
            }
        }
        cir.setReturnValue(builder.build());
    }

    @SuppressWarnings("unchecked")
    @Inject(
            method = "getActiveMachines(Ljava/lang/Class;)Ljava/util/Set;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false,
            require = 0
    )
    private <T> void ae2addon$getActiveMachines(Class<T> clazz, CallbackInfoReturnable<Set<T>> cir) {
        if (clazz != CraftingBlockEntity.class) {
            return;
        }
        ImmutableSet.Builder<T> builder = ImmutableSet.builder();
        for (Class<?> key : this.machines.keySet()) {
            if (clazz.isAssignableFrom(key)) {
                for (IGridNode node : this.machines.get(key)) {
                    if (node.isActive()) {
                        Object owner = node.getOwner();
                        if (clazz.isInstance(owner)) {
                            builder.add((T) owner);
                        }
                    }
                }
            }
        }
        cir.setReturnValue(builder.build());
    }

    @Inject(
            method = "getMachineNodes(Ljava/lang/Class;)Ljava/lang/Iterable;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false,
            require = 0
    )
    private void ae2addon$getMachineNodes(Class<?> clazz, CallbackInfoReturnable<Iterable<IGridNode>> cir) {
        if (clazz != CraftingBlockEntity.class) {
            return;
        }
        ImmutableSet.Builder<IGridNode> builder = ImmutableSet.builder();
        for (Class<?> key : this.machines.keySet()) {
            if (clazz.isAssignableFrom(key)) {
                builder.addAll(this.machines.get(key));
            }
        }
        cir.setReturnValue(builder.build());
    }
}
