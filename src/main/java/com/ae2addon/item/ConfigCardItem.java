package com.ae2addon.item;

import appeng.util.InteractionUtil;
import com.ae2addon.network.FeederHostResolver;
import com.ae2addon.util.MemoryCardHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * 配置存储卡：遵循 AE2 内存卡惯例（shift+右键 = 复制，普通右键 = 粘贴）。
 * 数据键与 AE2 内存卡共用（MemoryCardHelper.CFG_KEY）。
 */
public class ConfigCardItem extends Item {

    public ConfigCardItem() {
        super(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC));
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Level level = ctx.getLevel();
        var feeder = FeederHostResolver.resolve(level, ctx.getClickedPos(), ctx.getClickLocation());
        if (feeder == null) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (ctx.getPlayer() == null) {
            return InteractionResult.FAIL;
        }
        boolean copy = InteractionUtil.isInAlternateUseMode(ctx.getPlayer());
        boolean handled = copy
                ? MemoryCardHelper.handleCopy(feeder, ctx.getPlayer(), ctx.getItemInHand())
                : MemoryCardHelper.handlePaste(feeder, ctx.getPlayer(), ctx.getItemInHand());
        if (handled) {
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }
}
