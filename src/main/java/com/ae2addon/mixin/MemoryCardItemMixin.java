package com.ae2addon.mixin;

import appeng.items.tools.MemoryCardItem;
import appeng.util.InteractionUtil;
import com.ae2addon.network.FeederHostResolver;
import com.ae2addon.util.MemoryCardHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AE2 内存卡对 ME 接口（无限级）方块/面板的逻辑配置复制支持。
 * 遵循 AE2 原版惯例：shift+右键 = 复制，普通右键 = 粘贴。
 * 按 hitLocation 精确命中子部件，避免劫持同一根线缆上的其他部件（如多页接口）。
 */
@Mixin(MemoryCardItem.class)
public class MemoryCardItemMixin {

    @Inject(method = "useOn", at = @At("HEAD"), cancellable = true, remap = false)
    private void ae2addon$handleFeeder(UseOnContext ctx, CallbackInfoReturnable<InteractionResult> cir) {
        Level level = ctx.getLevel();
        var feeder = FeederHostResolver.resolve(level, ctx.getClickedPos(), ctx.getClickLocation());
        if (feeder == null) {
            return;
        }
        Player player = ctx.getPlayer();
        if (player == null) {
            return;
        }
        if (level.isClientSide) {
            cir.setReturnValue(InteractionResult.SUCCESS);
            return;
        }
        boolean copy = InteractionUtil.isInAlternateUseMode(player);
        boolean handled = copy
                ? MemoryCardHelper.handleCopy(feeder, player, ctx.getItemInHand())
                : MemoryCardHelper.handlePaste(feeder, player, ctx.getItemInHand());
        if (handled) {
            cir.setReturnValue(InteractionResult.CONSUME);
        }
    }
}
