package com.ae2addon.item;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 物质球：将大批量物品压缩为单个物品，右键展开到背包。
 */
public class MatterBallItem extends Item {

    public static final String NBT_KEY = "ae2addon_ball_key";
    public static final String NBT_AMOUNT = "ae2addon_ball_amount";

    public MatterBallItem() {
        super(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC));
    }

    private static CompoundTag getTag(ItemStack stack) {
        CustomData data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        return data.isEmpty() ? null : data.copyTag();
    }

    /** 创建物质球：记录物品 key + 数量（1.21 必须经 CustomData.update 写回）。 */
    public static ItemStack makeBall(AEItemKey itemKey, long amount, HolderLookup.Provider registries) {
        ItemStack ball = new ItemStack(com.ae2addon.init.ModItems.MATTER_BALL.get());
        CustomData.update(DataComponents.CUSTOM_DATA, ball, tag -> {
            tag.put(NBT_KEY, itemKey.toTagGeneric(registries));
            tag.putLong(NBT_AMOUNT, amount);
        });
        return ball;
    }

    @Nullable
    public static AEItemKey getKey(ItemStack ball, HolderLookup.Provider registries) {
        if (ball.isEmpty()) return null;
        CompoundTag tag = getTag(ball);
        if (tag == null || !tag.contains(NBT_KEY)) return null;
        AEKey key = AEKey.fromTagGeneric(registries, tag.getCompound(NBT_KEY));
        return key instanceof AEItemKey itemKey ? itemKey : null;
    }

    public static long getAmount(ItemStack ball) {
        if (ball.isEmpty()) return 0;
        CompoundTag tag = getTag(ball);
        if (tag == null || !tag.contains(NBT_AMOUNT)) return 0;
        return tag.getLong(NBT_AMOUNT);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack ball = player.getItemInHand(hand);
        if (level.isClientSide) {
            return InteractionResultHolder.success(ball);
        }

        AEItemKey key = getKey(ball, level.registryAccess());
        long amount = getAmount(ball);
        if (key == null || amount <= 0) {
            player.sendSystemMessage(Component.translatable("gui.ae2addon.matter_ball.empty"));
            ball.shrink(1);
            return InteractionResultHolder.success(ball);
        }

        long remaining = amount;
        int maxStackSize = Math.max(1, key.toStack(1).getMaxStackSize());
        while (remaining > 0) {
            int count = (int) Math.min(remaining, maxStackSize);
            ItemStack out = key.toStack(count);
            // addItem 可能已插入部分物品却返回 false，按剩余堆叠结算。
            // 创造模式背包已满时，原版会把未放入的堆叠直接清空，不能据此扣减球内余量。
            var inventory = player.getInventory();
            if (player.hasInfiniteMaterials() && inventory.getFreeSlot() < 0
                    && inventory.getSlotWithRemainingSpace(out) < 0) break;
            player.addItem(out);
            int inserted = count - out.getCount();
            remaining -= inserted;
            if (inserted < count) {
                break;
            }
        }

        if (remaining <= 0) {
            ball.shrink(1);
            player.sendSystemMessage(Component.translatable(
                    "gui.ae2addon.matter_ball.unpacked", amount, key.getDisplayName()));
        } else {
            if (remaining < amount) {
                final long updatedRemaining = remaining;
                if (ball.getCount() > 1) {
                    ItemStack single = ball.split(1);
                    CustomData.update(DataComponents.CUSTOM_DATA, single,
                            tag -> tag.putLong(NBT_AMOUNT, updatedRemaining));
                    if (!player.addItem(single)) {
                        player.drop(single, false);
                    }
                } else {
                    CustomData.update(DataComponents.CUSTOM_DATA, ball,
                            tag -> tag.putLong(NBT_AMOUNT, updatedRemaining));
                }
            }
            player.sendSystemMessage(Component.translatable(
                    "gui.ae2addon.matter_ball.partial", amount - remaining, key.getDisplayName(), remaining));
        }
        return InteractionResultHolder.success(ball);
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context,
                                List<Component> tooltip, TooltipFlag flag) {
        long amount = getAmount(stack);
        HolderLookup.Provider registries = context.registries();
        AEItemKey key = registries != null ? getKey(stack, registries) : null;
        if (key != null && amount > 0) {
            tooltip.add(Component.translatable("gui.ae2addon.matter_ball.tip.item",
                    key.getDisplayName()).withStyle(ChatFormatting.AQUA));
            tooltip.add(Component.translatable("gui.ae2addon.matter_ball.tip.amount",
                    String.format("%,d", amount)).withStyle(ChatFormatting.YELLOW));
            tooltip.add(Component.translatable("gui.ae2addon.matter_ball.tip.use")
                    .withStyle(ChatFormatting.GRAY));
        } else {
            tooltip.add(Component.translatable("gui.ae2addon.matter_ball.empty")
                    .withStyle(ChatFormatting.RED));
        }
    }
}
