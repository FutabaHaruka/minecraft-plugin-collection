# Minecraft Plugin Collection

本仓库维护六个 Minecraft Bukkit 插件和一个 Forge 1.20.1 模组，源码位于 [projects/](projects/)。

- [项目索引](PROJECT_INDEX.md)记录七个项目的版本、平台、源码来源和独立发布标签。
- [GitHub Releases](https://github.com/FutabaHaruka/minecraft-plugin-collection/releases)提供各版本的功能介绍、安装说明、部署 JAR 与 SHA-256 校验文件。
- [构建与发布指南](UPLOAD_GUIDE.md)说明本地构建、CI 检查和版本标签。
- [公开发布前检查](PUBLICATION_CHECKLIST.md)适用于源代码和 JAR 的公开分发。

Pull Request、`main` 更新和手动运行会构建七个项目，并将校验通过的 JAR 与 SHA-256 上传至对应的 GitHub Actions 运行。每个版本标签只构建和发布对应项目。冷启动和核心功能验证完成前，版本保持预发布状态。
