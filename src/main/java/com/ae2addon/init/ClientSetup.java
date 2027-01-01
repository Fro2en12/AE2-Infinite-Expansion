package com.ae2addon.init;

import com.ae2addon.AE2Addon;
import com.ae2addon.gui.AssemblerScreen;
import com.ae2addon.gui.InfiniteInterfaceScreen;
import com.ae2addon.gui.IntegratedCPUScreen;
import com.ae2addon.gui.Mode2ConfigScreen;
import com.ae2addon.gui.ModeSelectScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * 客户端设置：注册 GUI 界面、配置界面扩展点与 part 模型（单次注册，避免重复）。
 */
@EventBusSubscriber(modid = AE2Addon.MODID, value = Dist.CLIENT)
public class ClientSetup {

    public static void init(ModContainer container) {
        container.registerExtensionPoint(
                IConfigScreenFactory.class,
                (mc, parent) -> new com.ae2addon.client.gui.AE2AddonConfigScreen(parent));
        try {
            var models = appeng.items.parts.PartModelsHelper
                    .createModels(com.ae2addon.part.InfiniteInterfacePart.class);
            appeng.api.parts.PartModels.registerModels(models);
            AE2Addon.LOGGER.info("[ae2addon] part 模型已注册: {}", models.size());
        } catch (Throwable t) {
            AE2Addon.LOGGER.warn("[ae2addon] part 模型注册失败(构造期): ", t);
        }
    }

    @SubscribeEvent
    public static void onRegisterMenuScreens(RegisterMenuScreensEvent event) {
        event.register(ModMenuTypes.MODE_SELECT.get(), ModeSelectScreen::new);
        event.register(ModMenuTypes.MODE2_CONFIG.get(), Mode2ConfigScreen::new);
        event.register(ModMenuTypes.INTEGRATED_CPU.get(), IntegratedCPUScreen::new);
        event.register(ModMenuTypes.INFINITE_INTERFACE.get(), InfiniteInterfaceScreen::new);
        event.register(ModMenuTypes.ASSEMBLER.get(), AssemblerScreen::new);
    }
}
