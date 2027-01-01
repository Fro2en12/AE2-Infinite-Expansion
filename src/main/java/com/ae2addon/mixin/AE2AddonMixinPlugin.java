package com.ae2addon.mixin;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin 条件加载插件：检测 AE2 是否为 GT 系 fork（缺 ExecutingCraftingJob 类）。
 * 检测到 fork 时只禁用深度合成内部 mixin，保留 UI/工具/Grid/Accessor mixin。
 */
public final class AE2AddonMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LogManager.getLogger("ae2addon-mixin");

    /** GT 系 AE2 fork 检测结果（资源探测，不加载任何类） */
    private static final boolean GT_AE2 = detectGtAe2();

    private static boolean detectGtAe2() {
        boolean hasJobClass = AE2AddonMixinPlugin.class.getClassLoader()
                .getResource("appeng/crafting/execution/ExecutingCraftingJob.class") != null;
        if (!hasJobClass) {
            LOGGER.warn("[ae2addon] 检测到非标准 AE2（缺 ExecutingCraftingJob 类），"
                    + "深度合成 mixin 已禁用，集成 CPU 退化为基础功能（16 线程）");
        }
        return !hasJobClass;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!GT_AE2) {
            return true;
        }
        // GT fork 仅禁用依赖 ExecutingCraftingJob 的深度合成 mixin
        boolean disabled = mixinClassName.endsWith("CraftingCpuLogicMixin")
                || mixinClassName.endsWith("CraftingServiceMixin");
        if (disabled) {
            LOGGER.info("[ae2addon] GT AE2 兼容模式：跳过 mixin {}", mixinClassName);
        }
        return !disabled;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass,
                         String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass,
                          String mixinClassName, IMixinInfo mixinInfo) {
        if (mixinClassName.endsWith("CraftingCpuLogicMixin")) {
            boolean hasTaskLimit = false;
            boolean hasProviderLimit = false;
            for (MethodNode method : targetClass.methods) {
                if (!"executeCrafting".equals(method.name)) {
                    continue;
                }
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call) {
                        if (call.name.contains("ae2addon$limitTaskIteration")) {
                            hasTaskLimit = true;
                        } else if (call.name.contains("ae2addon$limitProviderIteration")) {
                            hasProviderLimit = true;
                        }
                    }
                }
            }
            if (hasTaskLimit && hasProviderLimit) {
                com.ae2addon.crafting.CraftingCompat.timeSliceActive = true;
            } else {
                LOGGER.warn("[ae2addon] CraftingCpuLogicMixin 时间片限流未完整命中 "
                        + "(taskLimit={}, providerLimit={})，保持 timeSliceActive=false（回退 16 线程）",
                        hasTaskLimit, hasProviderLimit);
            }
        }
    }
}
