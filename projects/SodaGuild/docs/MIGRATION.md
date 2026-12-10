# v3 → v4 数据迁移

## 自动迁移

自动迁移支持 v3 的 SQLite 文件。开始前请停止 v3 服务以及其他使用此数据库的进程。若远程库发现旧版 `guilds(name PRIMARY KEY, ...)` 结构，启动会在写入前停止。请确认保存原始 v3 数据的 SQLite 文件路径和存储配置。经校验的 v4 MySQL、MariaDB 和 PostgreSQL 数据库可直接打开。

1. 预检旧表结构、迁移表名占用、UUID、孤儿或重复记录、会长成员关系，以及去除颜色和格式后的名称冲突。请按报出的记录解决冲突后重试。
2. 检查 SQLite WAL checkpoint 的完成状态，并用 SQLite 自身生成一致的单文件快照。快照和 SHA-256 校验值完成后才开始写入。文件直接保存到 `migration.backup-directory`，启动日志会报告路径和 SHA-256。目录不可写或 checkpoint 未完成时，启动会停止。
3. 在同一个事务中把旧表重命名为 `*_v3_legacy`，创建 v4 表，为公会分配稳定的 `guild_id`，并迁移成员、权限、银行、设置和旧名映射。
4. 校验各表计数、单玩家单公会和会长关联，再写入 `guild_schema_history`。事务内失败会回滚。已经生成的快照和旧数据均可用于恢复。

## 用 YAML 快照迁移 v4 存储

1. 在源服安排公会数据停写窗口。使用管理面板的存储快照页，或运行 `/sodaguild admin storage export [名称]`。快照写入 SodaGuild 数据目录的 `snapshots/`，保留文件和导出摘要。
2. 准备独立的恢复目标。远程库使用 `storage.restore-target`，修改该配置后重启插件所在服务器。SQLite 可以让管理面板生成恢复文件，控制台也可在预检时指定恢复库名。SQLite 恢复文件位于 `snapshots/restore/`。
3. 预检并核对目标、表计数和 SHA-256 摘要。远程恢复使用 `/sodaguild admin storage preview <快照.yml>`，SQLite 使用 `/sodaguild admin storage preview <快照.yml> <恢复库名>`。导入时在管理面板重新输入文件名，或在控制台将 `preview` 换为 `import` 并在末尾提供预检得到的摘要。
4. 核对导入结果后停止服务，备份源库和配置。若 SodaGuild 数据目录有旧 Guild 接管时写下的 `.sodaguild-import-complete`，随旧配置一起移入备份目录，该记录绑定的是切换前的 SQLite 路径。将 `storage.type` 和相应连接字段或 `storage.sqlite-file` 指向验证过的恢复库。已用作新主库的 `storage.restore-target` 条目从运行配置移出，再启动服务核对成员、余额、活动进度和审计记录。保留原库、配置和接管记录供回退。

## 禁言与权限

- 旧版 `muted=true` 且 `muted_until` 为零或空值时转为永久禁言。正值保留原到期时间，已经到期的禁言保持过期。`muted=false` 时迁移为未禁言。
- 邀请和踢人使用独立权限规则。旧表没有对应记录时，采用 v3 的会长邀请和管理员踢人默认规则。旧 `OFFICER` 映射为 v4 的 `ADMIN`。
- 其他缺少等价 v4 授权的旧规则保存在 `guild_permissions_v3_legacy`。迁移记录会报告这些原始权限行的数量。
- 已有 v4 库直接使用当前保存的禁言和权限。缺少独立邀请或踢人规则的 v4 公会沿用自身当前的 `MEMBER_MANAGE` 门槛。

## v4 关联规则

`guilds.guild_id` 是所有成员、权限、银行、流水和迁移映射的关联键。`guild_name`、`guild_name_plain`、`guild_name_normalized` 仅用于展示和唯一名称查找。

## 回滚原则

不要手动删除 `*_v3_legacy`。若需回退，请停服、保留 v4 数据库副本，并恢复迁移前生成的 SQLite 备份或让旧版本重新指向旧表副本。插件不会自动删除新版数据或做破坏性回滚。
