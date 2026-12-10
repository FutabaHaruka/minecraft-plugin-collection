# PlaceholderAPI 变量

标识符为 `guild`，格式为 `%guild_<变量>%`。

## 变量列表

`id`, `name`, `name_plain`, `name_color`, `name_colour`, `tag`, `tag_color`, `chat_prefix`, `level`, `experience`, `required_experience`, `owner`, `member_count`, `motd`, `role`, `role_level`, `contribution`, `daily_contribution`, `joined_time`, `is_owner`, `is_officer`, `is_member`, `bank_balance`, `currency`, `has_guild`, `title`, `title_plain`。

## 聊天显示变量（异步安全）

下列变量只读取按 UUID 保存的不可变显示快照，不访问 Bukkit 对象、不读写数据库、不扫描全部公会，因此可以从异步聊天渲染线程调用：

`has_guild`, `is_member`, `id`, `name`, `name_plain`, `name_color`, `name_colour`, `tag`, `tag_color`, `chat_prefix`, `level`。

- 快照在插件启动、缓存加载完成后建立，并在创建、改名、标签/标签颜色、等级、成员加入/离开/解散等变更后增量更新；经验、银行等不影响聊天显示的提交不会重建快照。
- 同一公会的所有成员共享同一个不可变快照对象，查询为一次 `ConcurrentHashMap` 读取。
- 玩家没有公会时，除 `has_guild` / `is_member`（返回 `false`）外均返回空字符串。
- `level` 来自快照；异步侧请不要改用 Bukkit 服务读取。

## 其余变量（仅主线程）

`experience`, `required_experience`, `owner`, `member_count`, `motd`, `bank_balance`, `currency`, `role`, `role_level`, `contribution`, `daily_contribution`, `joined_time`, `is_owner`, `is_officer`, `title`, `title_plain` 读取实时公会缓存。它们只在主线程返回结果，异步调用返回空字符串。

## 取值说明

- `name` 应用 `placeholder.guild-name-prefix` 和 `placeholder.guild-name-suffix`，输出已翻译的颜色码（`§`）。
- `name_plain` 返回去掉颜色码的公会名。
- `id` 是永久数字 `guild_id`。
- `name_color` / `name_colour` 返回展示名中的第一个颜色码（`§a` 等）；`&l` 这类样式码不算颜色，未找到颜色时返回空字符串。
- `tag` 返回标签显示值（已翻译）；`tag_color` 返回标签显示值中的第一个颜色码。标签功能关闭（`features.tag-enabled: false`）不影响这两个变量本身，只影响 `chat_prefix` 的取值。
- `motd` 返回翻译后的公会公告。

## chat_prefix

`%guild_chat_prefix%` 用于在聊天格式中插入公会前缀，取值规则：

1. 公会存在标签可见文本且 `features.tag-enabled: true` 时，渲染 `placeholder.chat-prefix-tag-format`；
2. 否则渲染 `placeholder.chat-prefix-name-format`；
3. 渲染结果没有可见字符（空串、只有颜色码或只有空格）时返回空字符串，不会留下空的括号对；
4. 非空结果末尾自动补 `§r`（已以 `§r` 结尾时不重复），避免公会颜色污染后续聊天内容。

模板使用 `&` 颜色码和两个占位标记：

| 标记 | 含义 |
| --- | --- |
| `{name}` | 公会显示名（含 `guild-name-prefix`/`suffix`） |
| `{tag}` | 公会标签显示值 |

替换是一次从左到右的扫描，被替换进去的文本不会被再次解析，因此公会名或标签里出现 `{tag}` 之类的字符不会造成递归展开。未知标记（例如 `{player}`）按原样保留。

默认配置：

```yaml
placeholder:
  guild-name-prefix: ''
  guild-name-suffix: ''
  chat-prefix-name-format: '&7[{name}&7] '
  chat-prefix-tag-format: '&7[{tag}&7] '
```

示例输出（名称为 `&aSoda`，标签为 `&bTEA`）：

- 有标签：`§7[§bTEA§7] §r`
- 无标签：`§7[§aSoda§7] §r`
- 标签功能关闭：`§7[§aSoda§7] §r`

## 聊天插件接入示例

在支持 PlaceholderAPI 的聊天插件中，把 `%guild_chat_prefix%` 放在玩家名之前。示例中的 `{玩家名}` 和 `{消息}` 需换成该聊天插件自己的变量。

```text
%guild_chat_prefix%{玩家名}&7: &f{消息}
```

显示公会名称而不使用条件前缀时，可单独放入 `%guild_name%`。只需要无色名称时使用 `%guild_name_plain%`。若希望有标签时仍同时显示名称，把 `chat-prefix-tag-format` 改为 `&7[{tag}&7] &f{name} `。

- 修改 `placeholder.*` 或作为聊天快照输入的 `features.tag-enabled` 后，重启服务器使其生效。
- `%guild_chat_prefix%` 自动附加样式重置，默认模板自带尾随空格。
- `bank_balance`、`role` 等实时变量在异步聊天中返回空字符串。
