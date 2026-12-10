# SodaGuild API 写入兼容性

SodaGuild 4.0.0-rc1 保留 `com.guild.api` 包名。`GuildAPI` 的写入操作必须使用以下异步方法。

- `createGuildAsync`
- `disbandGuildAsync`
- `joinGuildAsync`
- `leaveGuildAsync`
- `kickMemberAsync`
- `upgradeGuildAsync`

这些方法必须从 Bukkit 主线程发起，返回 `CompletableFuture`。正常运行时，数据库提交后的缓存更新和对应 Bukkit 事件均在主线程完成。服务停用或主线程不可用时，Future 仍会结束，未发布的事件会跳过。普通写入如果已提交而缓存发布失败，会返回指出提交状态的异常。已提交的升级会返回写入的升级结果，即使此时无法发布缓存，也按已提交结算。若 Vault 或数据库无法确认结果，异常会提示管理员核对。

同步写方法保留在 v4 接口中，并立即抛出 `IllegalStateException`，避免在 Bukkit 主线程执行 JDBC。读取方法仍要求从 Bukkit 主线程调用。

Guild 3.0.4 的 API 使用具体类、静态实例入口和按名称查询。依赖该 API 的附属插件需要迁移到 v4 的 `GuildAPIProvider`、数字 `guild_id` 和异步写入接口后重新编译。SodaGuild 继续使用重建版 v4 的 Java 类型与事件名称。
