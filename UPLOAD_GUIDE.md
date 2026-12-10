# 构建与发布指南

## 本地构建

在仓库根目录运行相应的构建命令。六个 Bukkit 插件使用 JDK 8，Forge 模组使用 JDK 17。SodaGuild 使用 Maven 构建并执行测试。本地验证脚本需要 Python 3.11 或以上。

```bash
bash projects/CrownControl/build-offline.sh
bash projects/MintControl/build-offline.sh
bash projects/FakeCreativeGuard/build.sh
RUN_TESTS=1 bash projects/HarukaExchange/build.sh
bash projects/ImmortalersDelightRecipeFix/build.sh
bash projects/BreedConsumeControl/build-local.sh /path/to/Pixelmon-1.12.2-8.4.2-universal.jar
mvn -B -ntp -f projects/SodaGuild/pom.xml clean verify
```

这些命令使用各项目默认的部署文件名。可用与 CI 相同的验证器检查 JAR 并写入 SHA-256 文件。

```bash
python3 ci/projects.py verify CrownControl projects/CrownControl/CrownControl-1.0.0-rc8-p1.jar
python3 ci/projects.py verify SodaGuild projects/SodaGuild/target/SodaGuild-4.0.0-rc1.jar
```

FakeCreativeGuard 的构建脚本使用 Spigot 和 ProtocolLib 的固定公开版本并校验 SHA-256。也可通过 `SPIGOT_JAR` 和 `PROTOCOLLIB_JAR` 指定哈希匹配的本地文件。BreedConsumeControl 的 CI 从 Pixelmon 官方 Modrinth 项目获取 Forge 1.12.2 的 8.4.2 文件，下载地址和 SHA-512 固定在工作流中。依赖获取、校验或编译失败时，可在对应矩阵项查看原因。其他项目继续构建。

## GitHub Actions

PR、`main` 更新和手动运行在 GitHub 托管的 Ubuntu 上并行构建七个项目。HarukaExchange 和 SodaGuild 执行各自的自动化测试。验证对照运行时描述文件、构建声明、JAR 名称、入口类、类文件版本和源码资源。

七个项目都在验证通过后上传各自的部署 JAR 和 `.jar.sha256`。SodaGuild JAR 只允许打包经审核的 SQLite、重定位 HikariCP 和 SLF4J API 运行依赖。MySQL Connector/J 由管理员为服务端 JVM 单独配置。Bukkit、PlaceholderAPI 等编译依赖与存根留在构建环境中。

## 版本标签

在 `main` 上确认变更已合入，使用 `<项目>-v<运行时版本>` 创建并推送该项目的标签。标签大小写和版本必须与项目声明一致，标签提交必须能从 `main` 到达。SodaGuild 在 `pom.xml` 更新版本，Maven 在构建时将版本写入 `plugin.yml`。其他项目更新 `plugin.yml` 或 `mods.toml` 时，同步更新已有的 `pom.xml` 或 `MANIFEST.MF` 版本声明。CrownControl 和 MintControl 子目录中的发布脚本属于原独立仓库，合集使用这里的标签流程。当前版本标签见[项目索引](PROJECT_INDEX.md)。SodaGuild 4.0.0-rc1 的标签为 `SodaGuild-v4.0.0-rc1`。

例如，从已同步的 `main` 创建 CrownControl 标签。

```bash
git tag -a CrownControl-v1.0.0-rc8-p1 -m 'CrownControl 1.0.0-rc8-p1' origin/main
git push origin refs/tags/CrownControl-v1.0.0-rc8-p1
```

标签推送只构建该项目。发布任务使用该次构建的 JAR 与校验文件，核对远端标签指向的提交，通过校验后创建独立的预发布。预发布说明包含功能、目标平台、依赖、安装步骤、源码提交和运行验证状态。正式发布以匹配环境的冷启动与核心功能验证为前提。

维护已有发布说明时，可在仓库根目录按下列方式渲染正文。请使用已有标签所指的完整源码提交 SHA，并在渲染前确认当前项目声明的版本与该发布一致。

```bash
source_commit=$(git rev-parse 'CrownControl-v1.0.0-rc8-p1^{commit}')
python3 ci/release_notes.py CrownControl "$source_commit" > release-notes.md
```

重复运行时，工作流核对已有附件的 SHA-256 和新构建的 JAR 条目内容。ZIP 时间戳等容器元数据的差异不影响条目内容比对。工作流先上传 JAR，再上传校验文件。重跑时若草稿只有 JAR，会根据已有 JAR 补齐校验文件。内容冲突、草稿只剩与新 JAR 不匹配的校验文件、已发布版本缺少附件或标签指向变化时，任务失败并保留原有发布和附件。

下载同一版本的 JAR 和校验文件后，在两者所在目录校验。

```bash
sha256sum -c CrownControl-1.0.0-rc8-p1.jar.sha256
```
