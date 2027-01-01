package com.ae2addon.block;

import appeng.api.orientation.IOrientationStrategy;
import appeng.api.orientation.OrientationStrategies;
import appeng.api.upgrades.Upgrades;
import appeng.block.AEBaseEntityBlock;
import appeng.menu.locator.MenuLocators;
import appeng.util.InteractionUtil;
import com.ae2addon.gui.InfiniteInterfaceMenu;
import com.ae2addon.item.ConfigCardItem;
import com.ae2addon.util.MemoryCardHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

/**
 * ME 接口（无限级）— 机器供料站方块。
 */
public class InfiniteInterfaceBlock extends AEBaseEntityBlock<InfiniteInterfaceBE> {

    public InfiniteInterfaceBlock() {
        super(stoneProps().strength(3.0f).requiresCorrectToolForDrops());
        setBlockEntity(InfiniteInterfaceBE.class, null, null, null);
    }

    @Override
    public IOrientationStrategy getOrientationStrategy() {
        return OrientationStrategies.facing();
    }

    @Override
    public net.minecraft.world.item.Item asItem() {
        var ro = com.ae2addon.init.ModItems.INFINITE_INTERFACE_ITEM;
        if (ro != null && ro.isBound()) {
            return ro.get();
        }
        return super.asItem();
    }

    /** 带物品交互：升级卡直插（shift 全插），配置卡/内存卡遵循 AE2 惯例（shift 复制 / 右键粘贴）。 */
    @Override
    public ItemInteractionResult useItemOn(
            ItemStack heldStack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        boolean isCard = heldStack.getItem() instanceof ConfigCardItem
                || heldStack.getItem() instanceof appeng.items.tools.MemoryCardItem;
        boolean isUpgrade = !heldStack.isEmpty() && Upgrades.isUpgradeCardItem(heldStack.getItem());
        boolean sneaking = InteractionUtil.isInAlternateUseMode(player);

        if (level.isClientSide) {
            if (sneaking && !isCard && !isUpgrade) {
                return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
            }
            return ItemInteractionResult.sidedSuccess(true);
        }

        var hostBe = getBlockEntity(level, pos);
        if (hostBe != null && isUpgrade && hostBe.insertUpgradeCards(heldStack, sneaking ? 0 : 1)) {
            return ItemInteractionResult.CONSUME;
        }
        if (isCard && hostBe != null) {
            boolean handled = sneaking
                    ? MemoryCardHelper.handleCopy(hostBe, player, heldStack)
                    : MemoryCardHelper.handlePaste(hostBe, player, heldStack);
            if (handled) {
                return ItemInteractionResult.CONSUME;
            }
        }
        if (sneaking) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (player instanceof ServerPlayer serverPlayer) {
            openInterfaceGui(serverPlayer, level, pos);
            return ItemInteractionResult.sidedSuccess(false);
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    public InteractionResult useWithoutItem(
            BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (InteractionUtil.isInAlternateUseMode(player)) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) {
            return InteractionResult.sidedSuccess(true);
        }
        if (player instanceof ServerPlayer serverPlayer) {
            openInterfaceGui(serverPlayer, level, pos);
            return InteractionResult.sidedSuccess(false);
        }
        return InteractionResult.PASS;
    }

    private void openInterfaceGui(ServerPlayer serverPlayer, Level level, BlockPos pos) {
        var be = getBlockEntity(level, pos);
        if (be == null) {
            return;
        }
        serverPlayer.openMenu(
                new SimpleMenuProvider((containerId, inventory, ignored) ->
                        new InfiniteInterfaceMenu(containerId, inventory, be),
                        Component.translatable("gui.ae2addon.infinite_interface.title")),
                buffer -> MenuLocators.writeToPacket(buffer, MenuLocators.forBlockEntity(be)));
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new InfiniteInterfaceBE(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,
            BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) {
            return null;
        }
        return (lvl, pos, st, be) -> {
            if (be instanceof InfiniteInterfaceBE feeder) {
                feeder.serverTick();
            }
        };
    }
}
