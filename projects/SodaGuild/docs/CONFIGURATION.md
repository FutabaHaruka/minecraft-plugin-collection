# 配置说明

## 存储和旧目录接管

SodaGuild 从 `plugins/SodaGuild/config.yml` 读取配置。首次安装使用 `config-version: 4`。SQLite 默认使用 `plugins/SodaGuild/guilds.db`。可以通过 `storage.sqlite-file` 指定子目录中的 SQLite 文件，例如 `data/guilds.db`。路径必须位于该插件数据目录内，且各级目录和文件必须为普通路径。空的新实例可创建配置中的 SQLite 文件。如果发现旧目录、候选备份或导入记录，配置指向缺失的目标库时启动会停止。

从 `plugins/Guild/` 切换时，先停服，将旧 Guild JAR 移出 `plugins/`，并保留旧插件数据目录的完整备份。SodaGuild 会拒绝在旧 Guild 仍被服务器加载时启动。

- 当 SodaGuild 目录还没有配置和数据，且旧 Guild 有受支持的 SQLite 配置和数据库时，启动会先在 SodaGuild 目录内暂存快照，校验通过后再发布。旧 `config.yml`、实际使用的 SQLite 数据库、识别到的语言文件及 `buff.yml` 均按原始字节复制。导入适用于旧 `lang/zh_cn.yml`、`lang/zh_tw.yml`、`lang/en_US.yml`、`lang/en_us.yml` 和 `language` 指定的文件。
- `config-version: 1.1` 使用旧 Guild 实际读取的 `guilds.db`。旧文件中的单数 `guild.db` 注释和其他 SQLite 路径声明不会改变定位。若旧配置显式声明其他数据库类型，启动会要求管理员先明确实际数据来源。未转换的旧键保留在 `config.yml` 中，启动日志只列键名。
- `config-version: 4` 使用 `storage.type` 和 `storage.sqlite-file`。旧目录导入只接受 SQLite。对于原有 MySQL/MariaDB，请在 SodaGuild 中以 v4 配置明确填写 `storage.type: mysql`、`storage.mysql.host`、`storage.mysql.database`、`storage.mysql.username` 以及所需的 `storage.mysql.password`。端口和连接池分别默认使用 `3306` 和 `8`。
- 两个目录都已有数据时，SodaGuild 使用自身 v4 配置中显式指向的现有存储。先核对 `storage.type` 和 SQLite 路径或 MySQL 数据库名称。导入成功后，`.sodaguild-import-complete` 会记录导入库的相对路径，后续启动会按记录核对配置并复用该库。
- 发现旧 SQLite 非空 `-wal` 或 `-journal` 时，日志会列出确切文件及大小。保存数据库及其日志文件，并离线完成 SQLite 的 checkpoint 或回滚恢复。旧库中仍未确认的日志不能通过删除来解决。如果发现 `.sodaguild-import-pending`，请在停服状态下保留源库、暂存区及可能已发布的目标文件，核对其来源后准备一个空的新目标目录重新导入，或者恢复到经验证的目标库和配置。旧库、旧 JAR 和旧备份均保留在原位置。
- `migration.auto-migrate` 控制自动迁移旧 v3 SQL 架构，默认为 `true`。关闭时只接受现有 v4 架构。`migration.backup-directory` 指定 v3 SQLite 迁移备份目录，默认为 SodaGuild 数据目录下的 `backups`。旧 `migration.fail-read-only` 曾出现在模板中，但没有实现，启动校验失败时插件直接停用。

## 安装 MySQL 驱动

仅使用 `storage.type: mysql` 时，需要管理员单独安装 [MySQL 官方 Connector/J](https://dev.mysql.com/downloads/connector/j/)。选择兼容服务器 Java 8 及数据库版本、提供 `com.mysql.cj.jdbc.MysqlDataSource` 的版本。SodaGuild 的验证基线为 Connector/J 8.0.33。将驱动 JAR 放在服务器根目录下的 `jdbc/`，例如 `jdbc/mysql-connector-j-8.0.33.jar`。

从服务器根目录使用 `-cp` 和服务器 JAR 中 `META-INF/MANIFEST.MF` 的 `Main-Class` 启动。以下示例适用于主类为 `catserver.server.CatServerLaunch` 的 CatServer。将 `CatServer.jar` 替换为实际文件名，并保留原有的 JVM 参数与服务端参数。

Windows：

```powershell
java -cp "CatServer.jar;jdbc/*" catserver.server.CatServerLaunch nogui
```

Linux：

```sh
java -cp 'CatServer.jar:jdbc/*' catserver.server.CatServerLaunch nogui
```

SQLite 可以沿用原有启动命令。MySQL 模式中如果应用类路径上找不到所需 JDBC 类，SodaGuild 会记录安装提示并停止启动。

## 游戏功能

`config.yml` 中的运行选项如下。
- `guild.min-name-length` / `max-name-length`: 去颜色后的可见名称长度。
- `guild.max-title-length` / `max-tag-length`: 去颜色后的称号/标签可见长度。
- `guild.base-members` / `members-per-level`: 成员容量公式 `base + (level - 1) * per-level`。
- `guild.max-level`, `level-up-cost`, `upgrade-experience-base`: 升级限制及原版经验公式基数。
- `experience.*`: 击杀/挖掘/放置贡献。
- `features.*`: 银行、聊天、经验、等级、公告、标签、昵称、通知与 GUI 开关。
- `placeholder.guild-name-prefix` / `guild-name-suffix`: `%guild_name%` 额外前后缀。

`buff.yml` 支持按等级设置 `POTION`、`COMMAND`、`BOTH`、`NONE`。直接配置的 `effects` 使用 `效果名:增幅值`，从零起算。旧版 `potion.effects` 使用从一级起算的等级。`command.commands` 及直接配置的 `commands` 均支持 `%player%`、`%guild%`、`%level%`。文件大约每五秒检查一次，解析成功后在主线程启用。

旧版平铺语言文件会按原有的首个冒号解析，每个缺失条目回落到 SodaGuild 内置语言。旧文本中的具名占位符会保留，例如 `%name%`，可参照内置 `lang/zh_cn.yml` 改为相同条目的数字参数，例如 `{0}`。
