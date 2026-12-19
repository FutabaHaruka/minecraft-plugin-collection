# SodaGuild 指令清单

主指令为 `/sodaguild`，原有 `/guild` 和 `/gh` 可继续使用。`/guildchat <消息>`（别名 `/gc`、`/guildc`）和 `/guildgui [bank]` 也继续可用。

管理操作先检查 Bukkit 节点和公会内部角色，再按 `guild_id` 异步写入数据库。普通写入在主线程更新缓存后提示成功，银行操作以数据库提交结果和 Vault 结算结果为准。若系统提示结算待核对，应根据日志中的公会 ID、玩家 UUID 和金额对账后再决定如何处理。

| 指令 | 说明 |
|---|---|
| `/sodaguild create <名称>` | 创建公会；名称可含合法 Minecraft 颜色/格式代码。 |
| `/sodaguild info [名称]` | 查看自己的或指定公会信息与 `guild_id`。 |
| `/sodaguild list` / `/sodaguild listguilds` / `/sodaguild online` | 成员、公会、在线成员列表。 |
| `/sodaguild join <名称>` | 公开公会直接加入；非公开公会提交加入申请。 |
| `/sodaguild request cancel` | 取消自己的加入申请。 |
| `/sodaguild requests` / `/sodaguild accept <玩家>` | 查看及批准本工会加入申请。 |
| `/sodaguild invite <玩家>` / `/sodaguild accept` / `/sodaguild decline` | 邀请、接受、拒绝邀请。 |
| `/sodaguild leave` / `/sodaguild kick <玩家>` | 退出或移除成员；会长须先转让或解散。 |
| `/sodaguild promote <玩家>` / `/sodaguild demote <玩家>` / `/sodaguild transfer <玩家>` | 调整职位或转让会长。 |
| `/sodaguild rename <新名称>` | 原子改名；不改变 `guild_id`、成员、权限、资产或历史关联。 |
| `/sodaguild tag <标签>` | 修改公会标签，可在标签文字内使用 Minecraft 颜色代码。 |
| `/sodaguild tagcolor <颜色或 clear>` | 设置独立标签颜色，例如 `/sodaguild tagcolor &a`。`clear` 恢复标签文字原有样式。 |
| `/sodaguild motd <公告>` | 修改公会公告。 |
| `/sodaguild title set <玩家> <称号>` | 设置成员自定义称号。 |
| `/sodaguild title color <玩家> <颜色/格式>` | 设置称号颜色/格式代码。 |
| `/sodaguild title clear [玩家]` | 清除自定义称号，恢复职位默认称号。 |
| `/sodaguild member nickname <玩家> <昵称\|clear>` | 设置或清除成员昵称。 |
| `/sodaguild permission <权限键> <OWNER\|DEPUTY\|ADMIN\|MEMBER>` | 配置内部最低职位。 |
| `/sodaguild chat [消息]` / `/sodaguild officerchat [消息]` | 公会聊天、管理聊天；无消息时切换频道。 |
| `/sodaguild bank` / `/guildgui bank` | 打开银行信息面板。 |
| `/sodaguild balance` / `/sodaguild deposit <金额>` / `/sodaguild withdraw <金额>` | 查询、存入、取出公会银行余额（需 Vault 经济服务）。 |
| `/sodaguild upgrade` | 检查等级、经验阈值和费用后升级。 |
| `/sodaguild mute <玩家>` / `/sodaguild unmute <玩家>` | 管理成员公会聊天禁言状态。 |
| `/sodaguild settings invites\|notify` | 切换邀请接收和上线/下线通知。 |
| `/sodaguild top` | 按日贡献排行。 |
| `/sodaguild` / `/sodaguild gui` / `/guildgui` | 打开玩家面板。无公会时可创建、查找、加入和处理邀请。 |
| `/sodaguild activity` / `/guildgui activity` | 查看公会在线奖励的进度和发放记录。 |
| `/sodaguild admin gui` | 打开服务器管理面板，按权限查看和操作全服公会。 |
| `/sodaguild admin status\|flush\|list\|info\|members\|player\|dbcheck\|repair` | 管理员诊断。`repair` 提供只读报告。 |
| `/sodaguild admin buff status` | 控制台或持有 `guild.admin` 的管理员查询普通 BUFF、Pixelmon 分项状态、命中次数与异常。 |
| `/sodaguild admin buff reload` | 重载 BUFF 配置并显示实际运行状态。需要 `guild.admin`。 |
| `/sodaguild admin level <公会ID> <等级> <修订号> <原因>` | 修改等级。修订号见 `admin info <公会ID>`。 |
| `/sodaguild admin experience <set\|add\|remove> <公会ID> <数量> <修订号> <原因>` | 设置、增加或减少公会经验。 |
| `/sodaguild admin delete <公会ID> <再次输入公会ID> <修订号> <原因>` | 删除公会并保存删除快照。 |
| `/sodaguild admin activity <玩家UUID> [日期]` | 查询玩家活动奖励的发放状态。日期格式为 `YYYY-MM-DD`。 |
| `/sodaguild admin storage status\|export\|preview\|import` | 查看存储或管理 YAML 快照，具体用法见 [迁移说明](MIGRATION.md)。 |

邀请及加入申请管理使用 `invite` 阈值，踢出成员使用 `kick` 阈值。新建公会和缺少相应配置的已有 v4 公会自动沿用 `member_manage`。迁移保留旧版已定义的独立阈值。现有 Bukkit 节点 `guild.member.manage` 和 `guild.admin` 的覆盖规则继续生效。

邀请与申请按 `guild_id` 关联，默认 10 分钟过期。插件重启后，内存中的待处理邀请和申请会失效。
