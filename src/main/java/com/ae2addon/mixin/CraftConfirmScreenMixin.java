package com.ae2addon.mixin;

import appeng.client.gui.AEBaseScreen;
import appeng.client.gui.me.crafting.CraftConfirmScreen;
import appeng.core.localization.GuiText;
import appeng.core.localization.Tooltips;
import com.ae2addon.AE2Addon;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Method;

/**
 * 合成确认界面显示：集成 CPU 的哨兵值渲染为 ∞（或 config 覆盖文本/数值），
 * 仅对非模拟、有效 CPU 状态生效，不覆盖缺料警告（PartialPlan）。
 */
@Mixin(value = CraftConfirmScreen.class, remap = false)
public abstract class CraftConfirmScreenMixin {

    @Unique
    private static Method ae2addon$setTextContentMethod;

    @Unique
    private static long ae2addon$dispBytes() {
        return com.ae2addon.config.AE2AddonConfig.cpuDisplayBytes();
    }

    @Unique
    private static int ae2addon$dispThreads() {
        return com.ae2addon.config.AE2AddonConfig.cpuDisplayThreads();
    }

    @Unique
    private static MutableComponent ae2addon$statusComponent(long actualBytes, int actualCoProcessors) {
        Component bytesPart;
        if (actualBytes == Long.MAX_VALUE) {
            long bytes = ae2addon$dispBytes();
            String bytesText = com.ae2addon.config.AE2AddonConfig.cpuStorageText();
            bytesPart = !bytesText.isEmpty()
                    ? Component.literal(bytesText)
                    : bytes == Long.MAX_VALUE
                            ? Component.literal("∞")
                            : Tooltips.ofBytes(bytes);
        } else {
            bytesPart = Tooltips.ofBytes(actualBytes);
        }

        Component threadsPart;
        if (actualCoProcessors == Integer.MAX_VALUE - 1) {
            int threads = ae2addon$dispThreads();
            String threadsText = com.ae2addon.config.AE2AddonConfig.cpuThreadsText();
            threadsPart = !threadsText.isEmpty()
                    ? Component.literal(threadsText)
                    : threads == Integer.MAX_VALUE - 1
                            ? Component.literal("∞")
                            : Component.literal(String.valueOf(threads));
        } else {
            threadsPart = Component.literal(String.valueOf(Math.max(0, actualCoProcessors)));
        }

        return Component.translatable("gui.ae2addon.cpu.status", bytesPart, threadsPart);
    }

    @Redirect(method = "updateBeforeRender",
            at = @At(value = "INVOKE",
                    target = "Lappeng/core/localization/GuiText;"
                            + "text([Ljava/lang/Object;)"
                            + "Lnet/minecraft/network/chat/MutableComponent;"),
            require = 0)
    private MutableComponent ae2addon$infiniteConfirmStatus(GuiText instance, Object[] args) {
        if (instance != GuiText.ConfirmCraftCpuStatus || args == null || args.length < 2) {
            return instance.text(args);
        }
        long storage = args[0] instanceof Long l ? l : 0L;
        int processors = args[1] instanceof Integer i ? i : 0;
        if (storage != Long.MAX_VALUE && processors != Integer.MAX_VALUE - 1) {
            return instance.text(args);
        }
        return ae2addon$statusComponent(storage, processors);
    }

    @Inject(method = "updateBeforeRender", at = @At("RETURN"), require = 0)
    private void ae2addon$forceInfiniteCpuStatus(CallbackInfo callback) {
        var menu = ((CraftConfirmScreen) (Object) this).getMenu();
        if (menu == null) {
            return;
        }
        var plan = menu.getPlan();
        if (plan == null || plan.isSimulation() || menu.hasNoCPU()) {
            return;
        }
        long bytes = menu.getCpuAvailableBytes();
        int coProcessors = menu.getCpuCoProcessors();
        if (bytes != Long.MAX_VALUE && coProcessors != Integer.MAX_VALUE - 1) {
            return;
        }
        try {
            var screen = (CraftConfirmScreen) (Object) this;
            var method = ae2addon$setTextContentMethod;
            if (method == null) {
                method = AEBaseScreen.class.getDeclaredMethod(
                        "setTextContent", String.class, Component.class);
                method.setAccessible(true);
                ae2addon$setTextContentMethod = method;
            }
            method.invoke(screen, "cpu_status", ae2addon$statusComponent(bytes, coProcessors));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            AE2Addon.LOGGER.warn("[ae2addon] 强制覆盖 cpu_status 失败", exception);
        }
    }
}
