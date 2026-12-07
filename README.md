# Minecraft Plugin Collection

本仓库维护五个 Minecraft Bukkit 插件和一个 Forge 1.20.1 模组，源码位于 [projects/](projects/)。

- [项目索引](PROJECT_INDEX.md)记录版本、平台、来源提交与分发资格。
- [构建与发布指南](UPLOAD_GUIDE.md)说明本地构建、CI 检查和版本标签。
- [公开发布前检查](PUBLICATION_CHECKLIST.md)适用于源代码和 JAR 的公开分发。

Pull Request、`main` 更新和手动运行会构建六个项目。项目标签只构建对应项目。已核实分发资格的 JAR 和 SHA-256 可从相应 GitHub Actions 运行获取，匹配的标签在通过检查后创建 GitHub 预发布。
