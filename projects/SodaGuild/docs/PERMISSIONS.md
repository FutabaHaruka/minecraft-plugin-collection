# 权限节点与内部职位

## Bukkit 权限

| 节点 | 默认值 | 用途 |
|---|---:|---|
| `guild.*` | OP | 全部插件权限。 |
| `guild.admin` | OP | 服务器级管理员越权及 `/sodaguild admin`。 |
| `guild.create` | true | 创建公会。 |
| `guild.rename` | false | 服务器级改名授权。 |
| `guild.title.edit` | false | 服务器级称号编辑授权。 |
| `guild.title.color` | false | 服务器级称号颜色/格式授权。 |
| `guild.member.manage` | false | 服务器级成员管理授权。 |

## 工会内部职位

从高到低：`OWNER`（会长）、`DEPUTY`（副会长）、`ADMIN`（管理员）、`MEMBER`（成员）。旧数据迁移映射为：`OWNER → OWNER`、`OFFICER → ADMIN`、`MEMBER → MEMBER`；副会长是新版独立职位。

## 内部权限键

| 键 | 默认最低职位 |
|---|---|
| `RENAME`（对应 `guild.rename`） | OWNER |
| `TITLE_EDIT`（对应 `guild.title.edit`） | ADMIN |
| `TITLE_COLOR`（对应 `guild.title.color`） | ADMIN |
| `MEMBER_MANAGE`（对应 `guild.member.manage`） | DEPUTY |
| `ADMIN`（对应 `guild.admin`） | OWNER |

所有命令、GUI 和 API 写操作共享同一授权链；成员无法通过直接命令绕过 GUI 限制。
