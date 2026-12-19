# 配置说明

## 存储和旧目录接管

SodaGuild 从 `plugins/SodaGuild/config.yml` 读取配置。首次安装使用 `config-version: 4`。SQLite 默认使用 `plugins/SodaGuild/guilds.db`。可以通过 `storage.sqlite-file` 指定子目录中的 SQLite 文件，例如 `data/guilds.db`。路径必须位于该插件数据目录内，且各级目录和文件必须为普通路径。空的新实例可创建配置中的 SQLite 文件。如果发现旧目录、候选备份或导入记录，配置指向缺失的目标库时启动会停止。

从 `plugins/Guild/` 切换时，先停服，将旧 Guild JAR 移出 `plugins/`，并保留旧插件数据目录的完整备份。SodaGuild 会拒绝在旧 Guild 仍被服务器加载时启动。

- 当 SodaGuild 目录还没有配置和数据，且旧 Guild 有受支持的 SQLite 配置和数据库时，启动会先在 SodaGuild 目录内暂存快照，校验通过后再发布。旧 `config.yml`、实际使用的 SQLite 数据库、识别到的语言文件及 `buff.yml` 均按原始字节复制。导入适用于旧 `lang/zh_cn.yml`、`lang/zh_tw.yml`、`lang/en_US.yml`、`lang/en_us.yml` 和 `language` 指定的文件。
- `config-version: 1.1` 使用旧 Guild 实际读取的 `guilds.db`。旧文件中的单数 `guild.db` 注释和其他 SQLite 路径声明不会改变定位。若旧配置显式声明其他数据库类型，启动会要求管理员先明确实际数据来源。未转换的旧键保留在 `config.yml` 中，启动日志只列键名。
- `config-version: 4` 支持 `storage.type: sqlite`、`mysql`、`mariadb`、`postgresql`。旧目录导入仅支持 SQLite。远程后端从对应的 `storage.<type>` 子节读取 `host`、`port`、`database`、`username`、`password`、`pool-size`。MySQL 和 MariaDB 的默认端口是 `3306`，PostgreSQL 是 `5432`，主存储默认连接池大小是 `8`。
- 两个目录都已有数据时，SodaGuild 使用自身 v4 配置中显式指向的现有存储。先核对 `storage.type` 和 SQLite 路径或远程主机、端口及数据库名称。导入成功后，`.sodaguild-import-complete` 会记录导入库的相对路径，后续启动会按记录核对配置并复用该库。
- 远程主库需要已有 SodaGuild v4 数据。全新安装使用预先创建的空库时，显式设置 `storage.initialize-empty-database: true`。当主表 `guilds` 缺失而管理、活动或其他相关表仍存在时，启动会拒绝初始化，请核对原库与完整备份。
- 发现旧 SQLite 非空 `-wal` 或 `-journal` 时，日志会列出确切文件及大小。保存数据库及其日志文件，并离线完成 SQLite 的 checkpoint 或回滚恢复。旧库中仍未确认的日志不能通过删除来解决。如果发现 `.sodaguild-import-pending`，请在停服状态下保留源库、暂存区及可能已发布的目标文件，核对其来源后准备一个空的新目标目录重新导入，或者恢复到经验证的目标库和配置。旧库、旧 JAR 和旧备份均保留在原位置。
- `migration.auto-migrate` 控制自动迁移旧 v3 SQL 架构，默认为 `true`。关闭时只接受现有 v4 架构。`migration.backup-directory` 指定 v3 SQLite 迁移备份目录，默认为 SodaGuild 数据目录下的 `backups`。旧 `migration.fail-read-only` 曾出现在模板中，但没有实现，启动校验失败时插件直接停用。

## 安装远程数据库驱动

使用远程数据库时，将对应的 JDBC 驱动 JAR 放在服务器根目录的 `jdbc/`，并在 JVM 应用类路径加载。驱动应同时兼容服务器 Java 版本和数据库版本。SQLite 驱动随 SodaGuild 提供。

| 后端 | 驱动 | 所需 DataSource 类 |
|---|---|---|
| `mysql` | [MySQL Connector/J](https://dev.mysql.com/downloads/connector/j/) | `com.mysql.cj.jdbc.MysqlDataSource` |
| `mariadb` | MariaDB Connector/J | `org.mariadb.jdbc.MariaDbDataSource` |
| `postgresql` | PostgreSQL JDBC | `org.postgresql.ds.PGSimpleDataSource` |

从服务器根目录使用 `-cp` 和服务器 JAR 中 `META-INF/MANIFEST.MF` 的 `Main-Class` 启动。以下示例适用于主类为 `catserver.server.CatServerLaunch` 的 CatServer。将 `CatServer.jar` 替换为实际文件名，并保留原有的 JVM 参数与服务端参数。

Windows：

```powershell
java -cp "CatServer.jar;jdbc/*" catserver.server.CatServerLaunch nogui
```

Linux：

```sh
java -cp 'CatServer.jar:jdbc/*' catserver.server.CatServerLaunch nogui
```

SQLite 可以沿用原有启动命令。应用类路径缺少当前主库所需的 JDBC 类时，SodaGuild 会记录安装提示并停止启动。

远程恢复目标可在 `storage.restore-target` 指定 `type`（`mysql`、`mariadb` 或 `postgresql`）以及与主库子节相同的连接字段。恢复目标的默认连接池大小是 `4`，`initialize-empty-database` 默认允许导入流程为该独立空库准备表结构。主库与恢复目标须使用不同的数据库，配置指向相同主机、端口和库名时会被拒绝。恢复流程见 [迁移说明](MIGRATION.md)。

## 游戏功能

`config.yml` 中的运行选项如下。
- `guild.min-name-length` / `max-name-length`: 去颜色后的可见名称长度。
- `guild.max-title-length` / `max-tag-length`: 去颜色后的称号/标签可见长度。
- `guild.base-members` / `members-per-level`: 成员容量公式 `base + (level - 1) * per-level`。
- `guild.max-level`, `level-up-cost`, `upgrade-experience-base`: 升级限制及原版经验公式基数。
- `experience.*`: 击杀/挖掘/放置贡献。
- `features.*`: 银行、聊天、经验、等级、公告、标签、昵称、通知与 GUI 开关。
- `placeholder.guild-name-prefix` / `guild-name-suffix`: `%guild_name%` 额外前后缀。

## 公会在线奖励

`config.yml` 的 `activity.guild-online` 控制公会在线奖励。默认 `enabled: false`；旧配置文件里没有这一节时功能保持关闭，判定只看服务器自己的配置文件，不读取 JAR 内置默认层。解析成功后才应用：总开关立即生效，间隔、档数、奖项与时区从下一个结算日生效。禁用会立即停止新增计时与结算，已入账奖励保留。

- `interval-minutes`: 档位间隔，默认 30，范围 1–1440。每满一个间隔结算一档，之后继续累计下一档。
- `tiers-per-day`: 玩家每日最多结算档数，默认 4，范围 1–64。
- `timezone`: 结算自然日所用时区，默认 `Asia/Shanghai`。跨午夜拆分在线时间，未满档的余量不跨日。
- `rewards`: 基础奖励列表，同一档可组合多种奖励。
- `tiers`: 指定档位覆盖列表，键为 1 起的档位序号；未覆盖的档位使用 `rewards`。

奖励项类型：

| `type` | 说明 |
| --- | --- |
| `GUILD_EXPERIENCE` | 公会经验。`gold-equivalent` 与 `amount` 二选一。 |
| `MONEY` | 通过 Vault 向玩家发放 `amount` 金币。 |
| `PLAYER_EXPERIENCE` | 发放 `amount` 点原版经验。 |
| `COMMAND` | 逐条执行 `command` 模板，`executor` 为 `CONSOLE` 或 `OP`。 |

`gold-equivalent` 使用 `floor(等值金币 × guild.experience-amount / guild.experience-cost)` 折算，用有界整数计算，默认 `5000` 金币对应 `50` 公会经验。默认每 30 分钟结算一次，累计 30／60／90／120 分钟分别获得 50／100／150／200 公会经验。折算只作为参考价，不扣玩家钱包、不开启购买命令、不调用 Vault。

`COMMAND` 仅支持 `%player%`、`%uuid%`、`%tier%`、`%guild_id%` 四个占位符，单次替换；出现其他占位符时整份配置在解析阶段被拒绝。`executor: OP` 必须配置 `op-account`（执行账户 UUID），该账户离线或已失去 OP 时该项保留待发，同档其他奖励照常处理。命令模板编辑权限只交给受信服主。

```yaml
activity:
  guild-online:
    enabled: true
    interval-minutes: 30
    tiers-per-day: 4
    timezone: Asia/Shanghai
    rewards:
      - type: GUILD_EXPERIENCE
        gold-equivalent: 5000
    tiers:
      2:
        rewards:
          - type: GUILD_EXPERIENCE
            amount: 120
          - type: MONEY
            amount: 500
          - type: PLAYER_EXPERIENCE
            amount: 25
          - type: COMMAND
            executor: CONSOLE
            command: "say %player% 完成公会在线档位 %tier%"
          - type: COMMAND
            executor: OP
            op-account: "00000000-0000-0000-0000-000000000000"
            command: "say %player% 完成公会在线档位 %tier%"
```

计时与结算：入会成功后开始累计在线时间，无公会期间不累计；插件启用时已经在线的存量成员从启用时计起。使用单调时钟累计，只跟踪已入会且当前可获奖的在线玩家，奖励模块只保留一个最近截止任务。记录以 `玩家 UUID + 日期` 为键，重登、重启、被踢、解散或换会不恢复当天已结算额度。同一公会同日重登保留有效时长；换会清除未满档的旧会时长，已入账经验留在原公会。约每 5 分钟和档位边界保存进度，正常退出与停服保存尾段。

公会经验在事务内按增量入账并计入成员贡献，先提交后外发金币、原版经验与命令。Vault 缺失、玩家离线或指定 OP 暂不可用时该项保留待发，不提前发放、不自动重放结果不明项。管理员可在活动对账页查询待发、失败与结果待核对项。

玩家下次触发待发检查时，如果奖励已删除，或当前类型、金额、命令策略与账本不符，该项转为待核对（`UNCERTAIN`）。管理员可在 `/sodaguild admin gui` 的活动对账页查看原因。核对原始记录和外部系统流水前，请勿手动补发。

## 等级 BUFF

`buff.yml` 的顶层 `enabled` 控制普通公会 BUFF。`levels` 使用精确等级匹配，支持 `POTION`、`COMMAND`、`BOTH`、`NONE`。直接配置的 `effects` 使用从零起算的增幅值，旧版 `potion.effects` 仍从一级起算。`command.commands` 和直接配置的 `commands` 支持 `%player%`、`%guild%`、`%level%`，仅由受信任的服主管理。

编辑后执行 `/sodaguild admin buff reload`。文件解析成功后才应用新规则，失败时保留上一份有效配置。上线、重生、成员关系和公会等级变化会更新对应玩家的发放计划。退出或失去资格后停止续期，来源无法确认的现有效果保留至自然到期。

### 可选 Pixelmon 加成

在 CatServer 1.12.2 + Pixelmon 8.4.2 上，先设置 `pixelmon.enabled: true`，再逐项开启下表对应的 `enabled`。七项与普通 BUFF 的顶层 `enabled` 独立，默认都关闭。`levels` 中的 `"公会等级:数值"` 为门槛，到达多个门槛时同类只取最高一档。每个百分比型功能的预设为 5 级 2%、10 级 3%、20 级 5%，上限 5%。服主可降低等级或幅度，也可只开启需要的项目。

| 配置项 | 预设效果 |
| --- | --- |
| `battle-experience` | 增加对战获得的宝可梦经验，糖果等其他来源保持原值。 |
| `catch-combo-baseline` | 首次捕获的原生连锁为 1。10 级额外增加 2，20 级额外增加 3。服务端须开启原生捕捉连锁。 |
| `capture-rate` | 提高普通捕获使用的球种倍率。 |
| `breeding-speed` | 缩短牧场繁殖阶段等待。 |
| `move-skill-cooldown` | 缩短野外招式冷却。 |
| `extra-evs` | 小幅增加对战努力值，累积不足 1 的小数奖励，仍受 Pixelmon 原生上限约束。 |
| `egg-hatching` | 领取牧场蛋时按玩家累计不足整周期的减免，至少保留 1 周期。例如在 2% 档领取三枚各 20 周期的蛋，第三枚可减 1 周期。 |

更改后执行 `/sodaguild admin buff reload`，再用 `/sodaguild admin buff status` 检查桥接状态。触发对应行为后再次查看命中次数。配置加载成功不代表事件已经注册，事件命中也不能保证后续模组不会修改结果。缺少兼容的 Pixelmon 或 CatServer 事件桥时仍可使用普通公会 BUFF。

旧版平铺语言文件会按原有的首个冒号解析，每个缺失条目回落到 SodaGuild 内置语言。旧文本中的具名占位符会保留，例如 `%name%`，可参照内置 `lang/zh_cn.yml` 改为相同条目的数字参数，例如 `{0}`。

## 公会在线奖励

在 `config.yml` 的 `activity.guild-online` 中启用。只累计已入会玩家的在线时间。默认每满 30 分钟发一档，当天最多四档，使用 `Asia/Shanghai` 自然日，未满档时长不跨日。达到上限或换日保留已入账的公会经验。更改档位、奖励或时区从下一结算日生效。

```yaml
activity:
  guild-online:
    enabled: true
    interval-minutes: 30
    tiers-per-day: 4
    timezone: Asia/Shanghai
    rewards:
      - type: GUILD_EXPERIENCE
        gold-equivalent: 5000
    tiers:
      '2':
        rewards:
          - type: GUILD_EXPERIENCE
            amount: 50
          - type: MONEY
            amount: 500
          - type: PLAYER_EXPERIENCE
            amount: 25
          - type: COMMAND
            executor: CONSOLE
            command: 'say %player% 完成公会在线档位 %tier%'
```

`tiers` 的奖励列表覆盖这一档的基础奖励。`GUILD_EXPERIENCE` 可设置 `amount` 或 `gold-equivalent`。等值计算参考 `guild.experience-cost` 与 `guild.experience-amount`，默认 5000 金币对应 50 公会经验。`MONEY` 依赖 Vault；`PLAYER_EXPERIENCE` 使用原版经验点。

命令奖励在 `CONSOLE` 或已有 OP 权限的指定在线账户下执行，后者设置 `executor: OP` 及 `op-account`（账户 UUID）。使用 `%player%`、`%uuid%`、`%tier%` 和 `%guild_id%` 作为参数。服主应控制配置目录的写入权限。外部发放结果无法确认时会留在对账记录中。
