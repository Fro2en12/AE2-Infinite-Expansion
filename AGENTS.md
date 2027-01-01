# AE2 Addon — Infinite Expansion · AI 协作说明

> 给接手本仓库的 AI 助手：**动手前先读本文件**，再按需查阅下方文档索引。
> 最后更新 2026-09-21 · 代码基线 `4385986`（分支 `port/1.21.1`）

## 项目定位

Minecraft 1.21.1 / NeoForge 21.1.247 / Java 21 的 Applied Energistics 2 附属模组。modId `ae2addon`，版本 1.4.0。
为 AE2 引入无限存储与合成扩展，fork 自 `shengya434/AE2-Infinite-Expansion`（1.20.1 / Forge），本分支为 1.21.1 迁移 + 上游功能同步。

规模：90 个 Java 文件 / 21619 行；5 个方块、10 个物品、5 套菜单、11 个网络包、25 项配置。

维护方式：重构、迁移、缺陷修复与文档由 AI 协作完成；方向与验收由仓库维护者决定。

## 文档索引

技术文档**不在本仓库内**（避免污染 git），位于工作区 `E:\playground\docs\`：

| 想知道 | 看 |
|---|---|
| 架构分层、模块职责、核心机制原理 | `docs/AE2-Addon-开发概要说明书.md` |
| 某个功能在哪个文件 | `docs/AE2-Addon-源码地图.md` |
| 注册 ID、能力、网络协议、数据格式、配置项 | `docs/AE2-Addon-接口与数据参考.md` |
| 构建、验证、发布、常见改动配方 | `docs/AE2-Addon-开发与运维手册.md` |
| 文档规划与公共口径基准 | `docs/AE2-Addon-文档地图.md` |
| 写文档的规范 | `docs/技术文档写作手册.md` |
| 平台差异与坑的来龙去脉 | `E:\playground\cairn\ae2-fork-1.21.1-上游演进合并.md` |

## 硬约束（违反会出问题）

1. **需要被合成簇识别的方块必须继承 `CraftingUnitBlock`**（集成 CPU、装配处理器核心）—— `CraftingBlockEntity` 在就绪回调中会把方块强转为 `AbstractCraftingUnitBlock`，改成 `Block` 会类型转换失败。
   ⚠️ 反例：无限合成存储器与无限并行处理单元**已普通方块化**（`extends BaseEntityBlock`，作为集成 CPU 多方块的内部元件材料），不要误改回去。
2. **1.21.1 数据包目录必须单数**（`recipe/`、`loot_table/`）—— 用复数不会报错，配方与战利品表会**静默失效**。
3. **混入不得在配置加载前触碰业务类静态初始化** —— 会以 `ExceptionInInitializerError` 中止服务端启动；需要默认值时用字面量，配置读取延后到运行期。
4. **容器屏幕的 `renderBg` 保持空实现** —— 1.21.1 的 `renderBackground` 内部会回调它，递归会栈溢出。
5. **混入回调的返回值容器自带取消语义** —— 再显式 `cancel()` 会抛 `CancellationException`。
6. **`FMLCommonSetupEvent` 走 MOD 总线** —— `@EventBusSubscriber` 不加 `bus = Bus.MOD` 收不到。

## 构建与验证

```powershell
cd E:\playground\AE2-Infinite-Expansion
.\gradlew compileJava     # 快速语法与类型检查
.\gradlew build           # 完整构建，产物在 build/libs/
.\gradlew runServer       # 服务端冒烟，判据见下
```

仓库**没有自动化测试套件**，行为验证以服务端冒烟为主；涉及混入与合成结算的改动需在真实存档中复验。

冒烟通过判据（日志依次出现）：`AE2 Addon — Infinite Expansion 1.4.0 (ae2addon)` → `✅ AE2 Addon loaded!` → `⚡ Unlimited Cell Handler registered` → `Done (Xs)! For help, type "help"`（主判据）。本机历史通过记录：Done 6.379s / 6.664s / 11.128s。

⚠️ **`runData` 目前无产出**：`build.gradle` 里虽有 `data` 运行配置，但源码没有 `GatherDataEvent` 与 `DataProvider`，数据资源全部手写在 `src/main/resources/`，`src/generated/` 并不存在。

## 术语口径（全篇统一）

方块实体 = Block Entity · 混入 = Mixin · 样板 = AE2 Pattern · 网络 = AE2 ME 网格 · 能力 = NeoForge Capability。

## 平台差异速查（上游 1.20.1 → 本分支）

完整映射表见 `cairn/ae2-fork-1.21.1-上游演进合并.md`。高频几条：

- `ResourceLocation` 已移除 String 构造，改用 `tryParse` / `parse`
- `ItemStack.save` 与 `ItemStack.parseOptional` 需要 `HolderLookup.Provider`
- `IPatternDetails#getOutputs()` 返回 `List<GenericStack>`，不再是数组
- 战利品函数 `copy_nbt` 已移除，改用 `copy_components`，且需方块实体实现组件钩子
- `IPart#getCapability` 已移除；部件能力经 `RegisterPartCapabilitiesEvent` 注册

## 改动完成后必做

1. `.\gradlew compileJava` 通过；
2. 涉及运行时行为的改动，跑一次服务端冒烟；
3. 改了注册项、配置项或版本号时，同步更新 `docs/AE2-Addon-文档地图.md` 第三节的公共口径基准。
