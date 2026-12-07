# 项目索引

`projects/` 是合集的维护入口。版本取自 Bukkit `plugin.yml` 或 Forge `META-INF/mods.toml`。来源提交是同步时核对的独立仓库提交号。源码同步也纳入了经审查的工作区改动和构建入口。

| 项目 | 声明版本 | 目标平台 | 来源提交 | 构建与分发状态 |
| --- | --- | --- | --- | --- |
| [BreedConsumeControl](projects/BreedConsumeControl/) | `1.8.5` | Minecraft 1.12.2、CatServer、Pixelmon 8.4.2、Java 8 | `ca006c95ee4b91c4d95e699db996c56262b21833` | 使用 Modrinth 上的官方 Pixelmon 8.4.2 作编译依赖。分发授权待核实，仅报告构建。 |
| [CrownControl](projects/CrownControl/) | `1.0.0-rc8-p1` | Minecraft 1.12.2、Bukkit/Forge 混合端、Pixelmon 8.x、Java 8 | `60ff5c4160ffff7d75ac4e344a76ddc5a38a7ddc` | 包含独立 MIT 许可文本。允许通过 CI 产物与标签预发布分发。 |
| [FakeCreativeGuard](projects/FakeCreativeGuard/) | `1.1.0` | Minecraft 1.12.2、Bukkit/Spigot、Java 8，兼容 CatServer，可选 ProtocolLib | `c719a37880f628a22c9af944768445db59043fa9` | 使用固定的 Spigot API 1.12.2 和 ProtocolLib 4.8.0 编译。分发授权待核实，仅报告构建。 |
| [HarukaExchange](projects/HarukaExchange/) | `1.0.0` | Minecraft 1.12.2、Bukkit、Java 8 | `427f55d23d5fe186d5cd7f109d007112e1055dc8` | CI 执行现有逻辑测试。分发授权待核实，仅报告构建和测试。 |
| [ImmortalersDelightRecipeFix](projects/ImmortalersDelightRecipeFix/) | `1.1.0` | Minecraft 1.20.1、Forge 47.x、Java 17 | `741e7d3824a9c61c7badc5462f35ae26dc606585` | MIT 声明见 `mods.toml`。自有修复源码经核对，Forge 编译存根在 JAR 外。允许通过 CI 产物与标签预发布分发。 |
| [MintControl](projects/MintControl/) | `1.0.0-rc17-p2` | Minecraft 1.12.2、Bukkit/Forge 混合端、Pixelmon 8.x、Java 8 | `b98858bdcaa7cdc8c1d5fb10d700b7081642bf66` | 包含独立 MIT 许可文本。允许通过 CI 产物与标签预发布分发。 |

FakeCreativeGuard 的源码基线为 `4f447f035d2ccdde5a5f335bd1d4d97b07f5dbba`。同步时确认 `ProtocolHook.java` 与独立仓库工作区内容一致。

状态列记录分发资格。实际构建结果以 GitHub Actions 对应运行为准，已发布版本以 GitHub Releases 为准。冷启动和核心功能验证完成前，允许发布的版本一律标记为预发布。
