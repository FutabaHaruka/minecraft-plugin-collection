# PlaceholderAPI 变量

标识符为 `guild`，格式为 `%guild_<变量>%`。

`id`, `name`, `tag`, `tag_color`, `name_color`, `name_colour`, `level`, `experience`, `required_experience`, `owner`, `member_count`, `motd`, `role`, `role_level`, `contribution`, `daily_contribution`, `joined_time`, `is_owner`, `is_officer`, `is_member`, `bank_balance`, `currency`, `has_guild`, `title`, `title_plain`。

说明：

- `name` 应用 `placeholder.guild-name-prefix` 和 `placeholder.guild-name-suffix`。
- `id` 是永久数字 `guild_id`。
- `name_color` / `name_colour` 返回展示名中的第一个合法颜色码；新版不把颜色作为身份字段。
- PlaceholderAPI 若从异步线程调用，插件返回空字符串以避免跨线程访问 Bukkit/缓存。
