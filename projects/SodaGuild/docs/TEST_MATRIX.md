# 测试矩阵

## 自动化

安装 Java 8 JDK 和 Maven，在项目目录执行 `mvn -B -ntp clean verify`。构建成功后，发布 JAR 位于 `target/SodaGuild-4.0.0-rc1.jar`。

- `GuildName`：颜色/格式合法性、控制字符、颜色不同但 plain 名相同的标准化冲突。
- `MemberTitle`：设置、颜色/格式、清除与默认回退。
- `Guild`：不可变 ID、连续改名、转让会长、成员角色不变量。
- Repository：创建、事务改名、成员/权限/银行不变、单玩家单公会。
- Migration：v3 到 v4、备份、映射、冲突停止、幂等和回滚。
- 并发：同名创建/改名、入会竞争、缓存提交顺序。
- `RequestRegistry`：申请仅保留 `guild_id`、十分钟过期拒绝、改名后仍按原 ID 解析请求。

## CatServer 1.12.2 人工验证（STABLE 前必须完成）

1. 准备包含原 `guilds.db` 的隔离副本，首次启动确认生成备份和迁移报告。
2. 创建公会，记录 `guild_id`；连续两次改名、转让会长、重启后确认 ID、成员、权限、等级、经验和银行余额不变。
3. 检查颜色/格式名称、称号、GUI、聊天和 PAPI 展示。
4. 检查 Owner/Deputy/Admin/Member 的 rename/title/member 管理权限；普通成员直接命令不得绕过。
5. 检查 Vault 经济桥接的银行存取金额及失败补偿。
6. 并发执行改名/加入，核对数据库唯一约束和日志。

未完成实际 CatServer 验证时，构建产物只能标记为候选版，不得标记 STABLE。
