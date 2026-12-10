# 项目索引

`projects/` 是合集的维护入口。SodaGuild 的版本取自 Maven `pom.xml`，并在构建时写入 `plugin.yml`。其他项目的版本取自 Bukkit `plugin.yml` 或 Forge `META-INF/mods.toml`。索引记录同步时核对的独立仓库提交或重建源码来源。

| 项目 | 独立发布标签 | 目标平台 | 源码来源 |
| --- | --- | --- | --- |
| [BreedConsumeControl](projects/BreedConsumeControl/) | `BreedConsumeControl-v1.8.5` | Minecraft 1.12.2、CatServer、Pixelmon 8.4.2、Java 8 | `ca006c95ee4b91c4d95e699db996c56262b21833` |
| [CrownControl](projects/CrownControl/) | `CrownControl-v1.0.0-rc8-p1` | Minecraft 1.12.2、Bukkit/Forge 混合端、Pixelmon 8.x、Java 8 | `60ff5c4160ffff7d75ac4e344a76ddc5a38a7ddc` |
| [FakeCreativeGuard](projects/FakeCreativeGuard/) | `FakeCreativeGuard-v1.1.0` | Minecraft 1.12.2、Bukkit/Spigot 或 CatServer、Java 8，可选 ProtocolLib | `c719a37880f628a22c9af944768445db59043fa9` |
| [HarukaExchange](projects/HarukaExchange/) | `HarukaExchange-v1.0.0` | Minecraft 1.12.2、Bukkit/Spigot 或 CatServer、Java 8 | `427f55d23d5fe186d5cd7f109d007112e1055dc8` |
| [ImmortalersDelightRecipeFix](projects/ImmortalersDelightRecipeFix/) | `ImmortalersDelightRecipeFix-v1.1.0` | Minecraft 1.20.1、Forge 47.x、Java 17 | `741e7d3824a9c61c7badc5462f35ae26dc606585` |
| [MintControl](projects/MintControl/) | `MintControl-v1.0.0-rc17-p2` | Minecraft 1.12.2、Bukkit/Forge 混合端、Pixelmon 8.x、Java 8 | `b98858bdcaa7cdc8c1d5fb10d700b7081642bf66` |
| [SodaGuild](projects/SodaGuild/) | `SodaGuild-v4.0.0-rc1` | Minecraft 1.12.2、Bukkit/Spigot 或 CatServer、Java 8，可选 PlaceholderAPI、Vault | v4 独立重建源码 |

FakeCreativeGuard 的源码基线为 `4f447f035d2ccdde5a5f335bd1d4d97b07f5dbba`。同步时确认 `ProtocolHook.java` 与独立仓库工作区内容一致。

七个项目分别通过各自的标签发布部署 JAR 和 SHA-256。已发布版本、功能介绍与安装说明见 [GitHub Releases](https://github.com/FutabaHaruka/minecraft-plugin-collection/releases)。冷启动和核心功能验证完成前，版本保持预发布状态。

CrownControl 和 MintControl 的许可证见各自项目目录。ImmortalersDelightRecipeFix 的许可声明见 `mods.toml`。
