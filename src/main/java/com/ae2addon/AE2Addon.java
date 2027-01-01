package com.ae2addon;

import com.ae2addon.init.ModBlockEntities;
import com.ae2addon.init.ModBlocks;
import com.ae2addon.init.ModItems;
import com.ae2addon.init.ModMenuTypes;
import com.ae2addon.network.FeederMarkPacket;
import com.ae2addon.network.FeederSettingPacket;
import com.ae2addon.network.FeederStatusPacket;
import com.ae2addon.network.FeederTargetPacket;
import com.ae2addon.network.FeederTogglePacket;
import com.ae2addon.network.LaneListPacket;
import com.ae2addon.network.Mode2ConfigPacket;
import com.ae2addon.network.OrderListPacket;
import com.ae2addon.network.SetCellModePacket;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(AE2Addon.MODID)
public class AE2Addon {
    public static final String MODID = "ae2addon";
    public static final Logger LOGGER = LogManager.getLogger();

    private static final String PROTOCOL_VERSION = "1";

    public AE2Addon(IEventBus modEventBus, ModContainer modContainer) {
        ModItems.ITEMS.register(modEventBus);
        ModItems.CREATIVE_TABS.register(modEventBus);
        ModBlocks.BLOCKS.register(modEventBus);
        ModBlockEntities.BLOCK_ENTITIES.register(modEventBus);
        ModMenuTypes.MENUS.register(modEventBus);

        com.ae2addon.config.AE2AddonConfig.register();
        modEventBus.addListener(com.ae2addon.config.AE2AddonConfig::onConfigEvent);

        modEventBus.addListener(AE2Addon::onRegisterCapabilities);
        modEventBus.addListener(AE2Addon::onRegisterPartCapabilities);

        NeoForge.EVENT_BUS.register(com.ae2addon.crafting.BatchedCraftingQueue.class);
        NeoForge.EVENT_BUS.addListener(AE2Addon::onServerStopped);

        modEventBus.addListener(AE2Addon::registerPayloads);

        modEventBus.addListener((net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent event) ->
                event.enqueueWork(() -> {
                    appeng.blockentity.AEBaseBlockEntity.registerBlockEntityItem(
                            ModBlockEntities.INFINITE_CRAFTING_STORAGE.get(),
                            ModItems.INFINITE_CRAFTING_STORAGE_ITEM.get());
                    appeng.blockentity.AEBaseBlockEntity.registerBlockEntityItem(
                            ModBlockEntities.INFINITE_CO_PROCESSING.get(),
                            ModItems.INFINITE_CO_PROCESSING_ITEM.get());
                    appeng.blockentity.AEBaseBlockEntity.registerBlockEntityItem(
                            ModBlockEntities.INTEGRATED_CPU.get(),
                            ModItems.INTEGRATED_CPU_ITEM.get());
                    appeng.blockentity.AEBaseBlockEntity.registerBlockEntityItem(
                            ModBlockEntities.INFINITE_INTERFACE.get(),
                            ModItems.INFINITE_INTERFACE_ITEM.get());
                    appeng.blockentity.AEBaseBlockEntity.registerBlockEntityItem(
                            ModBlockEntities.ASSEMBLER_CORE.get(),
                            ModItems.ASSEMBLER_CORE_ITEM.get());
                    appeng.menu.MenuOpener.addOpener(
                            ModMenuTypes.INTEGRATED_CPU.get(),
                            com.ae2addon.gui.IntegratedCPUMenu::openMenu);
                }));

        if (FMLEnvironment.dist.isClient()) {
            com.ae2addon.init.ClientSetup.init(modContainer);
        }

        LOGGER.info("✅ AE2 Addon loaded! Universal Storage Cells ready!");
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        com.ae2addon.crafting.BatchedCraftingQueue.clearAll();
        com.ae2addon.crafting.RequirementCalculator.clearCache();
        com.ae2addon.crafting.CraftingCompat.clearServerState();
        com.ae2addon.block.IntegratedCPURegistry.clear();
        com.ae2addon.block.AssemblerRegistry.clear();
        com.ae2addon.block.InfiniteInterfaceBE.clearActive();
        com.ae2addon.part.InfiniteInterfacePart.ACTIVE_PARTS.clear();
        com.ae2addon.util.ChatLog.clear();
    }

    private static void registerPayloads(final RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);
        registrar.playToServer(SetCellModePacket.TYPE, SetCellModePacket.STREAM_CODEC, SetCellModePacket::handle);
        registrar.playBidirectional(Mode2ConfigPacket.TYPE, Mode2ConfigPacket.STREAM_CODEC, Mode2ConfigPacket::handle);
        registrar.playToServer(FeederSettingPacket.TYPE, FeederSettingPacket.STREAM_CODEC, FeederSettingPacket::handle);
        registrar.playToServer(FeederTargetPacket.TYPE, FeederTargetPacket.STREAM_CODEC, FeederTargetPacket::handle);
        registrar.playToServer(FeederTogglePacket.TYPE, FeederTogglePacket.STREAM_CODEC, FeederTogglePacket::handle);
        registrar.playToServer(FeederMarkPacket.TYPE, FeederMarkPacket.STREAM_CODEC, FeederMarkPacket::handle);
        registrar.playToClient(FeederStatusPacket.TYPE, FeederStatusPacket.STREAM_CODEC, FeederStatusPacket::handle);
        registrar.playToClient(LaneListPacket.TYPE, LaneListPacket.STREAM_CODEC, LaneListPacket::handle);
        registrar.playToClient(OrderListPacket.TYPE, OrderListPacket.STREAM_CODEC, OrderListPacket::handle);
        registrar.playToServer(com.ae2addon.network.FeederReturnPacket.TYPE,
                com.ae2addon.network.FeederReturnPacket.STREAM_CODEC,
                com.ae2addon.network.FeederReturnPacket::handle);
        registrar.playToServer(com.ae2addon.network.AssemblerPagePacket.TYPE,
                com.ae2addon.network.AssemblerPagePacket.STREAM_CODEC,
                com.ae2addon.network.AssemblerPagePacket::handle);
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    public static CompoundTag cellTag(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    public static void setCellTag(ItemStack stack, CompoundTag tag) {
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    private static void onRegisterCapabilities(
            final net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent event) {
        // NeoForge 1.21.1: AE2 GridHelper.getNodeHost 只查询 IN_WORLD_GRID_NODE_HOST 能力，
        // 且 AE2 仅自动为自身 AEBlockEntities 注册；外部模组 BE 必须显式注册才能接入线缆/网络。
        event.registerBlockEntity(appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST,
                ModBlockEntities.INFINITE_CRAFTING_STORAGE.get(), (be, ctx) -> be);
        event.registerBlockEntity(appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST,
                ModBlockEntities.INFINITE_CO_PROCESSING.get(), (be, ctx) -> be);
        event.registerBlockEntity(appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST,
                ModBlockEntities.INTEGRATED_CPU.get(), (be, ctx) -> be);
        event.registerBlockEntity(appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST,
                ModBlockEntities.INFINITE_INTERFACE.get(), (be, ctx) -> be);
        event.registerBlockEntity(appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST,
                ModBlockEntities.ASSEMBLER_CORE.get(), (be, ctx) -> be);
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,
                ModBlockEntities.INFINITE_INTERFACE.get(),
                (be, side) -> ((com.ae2addon.block.InfiniteInterfaceBE) be).getItemHandler(side));
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK,
                ModBlockEntities.INFINITE_INTERFACE.get(),
                (be, side) -> ((com.ae2addon.block.InfiniteInterfaceBE) be).getNetworkFluidHandler());
        event.registerBlockEntity(appeng.api.AECapabilities.ME_STORAGE,
                ModBlockEntities.INFINITE_INTERFACE.get(),
                (be, side) -> {
                    var grid = ((com.ae2addon.block.InfiniteInterfaceBE) be).getMainNode().getGrid();
                    return grid == null ? null : grid.getStorageService().getInventory();
                });
        if (com.ae2addon.compat.MekanismGasCompat.isLoaded()) {
            // 化学能力注册完全关在惰性门面中，主类字节码不含任何 mekanism.* 符号
            com.ae2addon.compat.MekanismChemCompat.registerBlockCapabilities(event);
        }
    }

    private static void onRegisterPartCapabilities(
            appeng.api.parts.RegisterPartCapabilitiesEvent event) {
        event.register(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,
                (com.ae2addon.part.InfiniteInterfacePart part, net.minecraft.core.Direction side) ->
                        part.getNetworkItemHandler(),
                com.ae2addon.part.InfiniteInterfacePart.class);
        event.register(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK,
                (com.ae2addon.part.InfiniteInterfacePart part, net.minecraft.core.Direction side) ->
                        part.getNetworkFluidHandler(),
                com.ae2addon.part.InfiniteInterfacePart.class);
        if (com.ae2addon.compat.MekanismGasCompat.isLoaded()) {
            com.ae2addon.compat.MekanismChemCompat.registerPartCapabilities(event);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean COMPAT_UPGRADES =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public static void ensureCompatUpgrades() {
        if (COMPAT_UPGRADES.get()) {
            return;
        }
        try {
            var block = ModBlocks.INFINITE_INTERFACE.get();
            registerInterfaceUpgrades(block);
            var partItem = ModItems.INFINITE_INTERFACE_PANEL_ITEM.get();
            registerInterfaceUpgrades(partItem);
            appeng.api.upgrades.Upgrades.add(
                    appeng.core.definitions.AEItems.SPEED_CARD.asItem(), block, 2);
            appeng.api.upgrades.Upgrades.add(
                    appeng.core.definitions.AEItems.SPEED_CARD.asItem(), partItem, 2);
            COMPAT_UPGRADES.set(true);
            LOGGER.info("[ae2addon] 升级卡注册完成（{} 张卡类型）",
                    appeng.api.upgrades.Upgrades.getMaxInstallable(
                            appeng.core.definitions.AEItems.CAPACITY_CARD.asItem(), block.asItem()));
        } catch (Throwable t) {
            LOGGER.warn("[ae2addon] 升级卡注册失败（将重试）", t);
        }
    }

    private static void addUpgradeSafe(net.minecraft.world.level.ItemLike card,
            net.minecraft.world.level.ItemLike machine, int max) {
        if (card == null || card.asItem() == Items.AIR) {
            return;
        }
        try {
            appeng.api.upgrades.Upgrades.add(card, machine, max);
        } catch (Throwable t) {
            LOGGER.warn("[ae2addon] 注册升级卡 {} 失败（已跳过，不阻塞其余卡片）: {}", card, t.toString());
        }
    }

    private static void registerInterfaceUpgrades(net.minecraft.world.level.ItemLike machine) {
        addUpgradeSafe(appeng.core.definitions.AEItems.CAPACITY_CARD.asItem(), machine, 4);
        addUpgradeSafe(appeng.core.definitions.AEItems.REDSTONE_CARD.asItem(), machine, 1);
        addUpgradeSafe(appeng.core.definitions.AEItems.INVERTER_CARD.asItem(), machine, 1);
        addUpgradeSafe(appeng.core.definitions.AEItems.CRAFTING_CARD.asItem(), machine, 1);
        addUpgradeSafe(com.ae2addon.compat.AppFluxPowerCompat.inductionCard(), machine, 1);
        addUpgradeSafe(com.ae2addon.compat.ExtendedAEPlusCompat.channelCard(), machine, 1);
        addUpgradeSafe(com.ae2addon.compat.ExtendedAEPlusCompat.virtualCraftingCard(), machine, 1);
    }
}
