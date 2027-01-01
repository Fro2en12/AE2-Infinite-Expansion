package com.ae2addon.block;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.jetbrains.annotations.Nullable;

/**
 * 无限合成存储器 — 已取消 CPU 功能（普通方块化）。
 * <p>
 * 不再继承 CraftingUnitBlock：不会参与 AE2 合成 CPU 结构、没有 formed 材质。
 * 仍保留网格节点（通过 BE），可以像普通方块一样接入 AE 网络（接智能线缆等）。
 * 现在的用途：作为 集成型CPU（IntegratedCPU）多方块的内部元件材料。
 */
public class InfiniteCraftingStorageBlock extends BaseEntityBlock {

    public InfiniteCraftingStorageBlock() {
        this(BlockBehaviour.Properties.of()
                .mapColor(MapColor.COLOR_GRAY)
                .strength(3.0f)
                .requiresCorrectToolForDrops());
    }

    private InfiniteCraftingStorageBlock(BlockBehaviour.Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return BlockBehaviour.simpleCodec(InfiniteCraftingStorageBlock::new);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context,
            List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        super.appendHoverText(stack, context, tooltipComponents, tooltipFlag);
        tooltipComponents.add(Component.translatable("tooltip.ae2addon.infinite_crafting_storage.usage"));
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new InfiniteCraftingStorageBE(pos, state);
    }
}