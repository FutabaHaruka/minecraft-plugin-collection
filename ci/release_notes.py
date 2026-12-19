import argparse
import re
import sys

from projects import PROJECTS, SODA_GUILD, declaration


RELEASE_NOTES = {
    "BreedConsumeControl": (
        "管理 Pixelmon 孵蛋的遗传与亲本消耗规则。1.8.5 支持两只亲本分别用力量道具锁定不同的个体值，"
        "并将旧配置自动备份、迁移至 v3。",
        "适用于 Minecraft 1.12.2、CatServer 和 Java 8，需要 Pixelmon 8.4.2。",
        "停服后将本页的 JAR 放入 `plugins/`，替换旧版 JAR 并保留现有配置。"
        "完整启动后用 `/breedconsume status` 查看生效设置。",
    ),
    "CrownControl": (
        "管理 Pixelmon 原生金色与银色王冠的极限训练，支持按精灵名单、类别、权限、冷却、费用和概率控制使用，"
        "并记录操作审计。",
        "适用于 Minecraft 1.12.2 的 Bukkit/Forge 混合端（如 CatServer）和 Java 8，需要 Pixelmon 8.x"
        "（原生王冠事件面向 8.4.x）。可选依赖为 Vault、PlayerPoints 和 PlaceholderAPI。",
        "停服后将本页的 JAR 放入 `plugins/`，完整启动后用 `/crownc status` 检查事件桥。"
        "规则配置位于 `plugins/CrownControl/config.yml`。",
    ),
    "FakeCreativeGuard": (
        "拦截未授权的创造模式切换，并限制异常创造状态下的方块和容器交互。"
        "启用 ProtocolLib 时可额外检查创造背包操作。违规记录保存在 `plugins/FakeCreativeGuard/security.log`。",
        "适用于 Minecraft 1.12.2 的 Bukkit/Spigot 服务端和 Java 8，目标环境也包括 CatServer。"
        "可选依赖为兼容服务端的 ProtocolLib 4.x。",
        "停服后将本页的 JAR 放入 `plugins/` 并完整启动。"
        "需要使用创造模式的工作人员应具备 `fakecreativeguard.bypass` 权限，默认仅 OP 拥有。",
    ),
    "HarukaExchange": (
        "提供双材料换一份产物的物品兑换菜单。玩家可单次或批量兑换，管理员可用游戏内界面编辑配方，"
        "并迁移旧版 XinxinExchange 的兑换记录。",
        "适用于 Minecraft 1.12.2 的 Bukkit/Spigot 或 CatServer 服务端和 Java 8，无必需的额外插件。",
        "停服后将本页的 JAR 放入 `plugins/`，完整启动后用 `/hxe help` 查看管理和使用命令。",
    ),
    "ImmortalersDelightRecipeFix": (
        "过滤 Immortalers Delight 受影响版本的配方调试日志，保留正常的配方判定、加工和物品消耗。"
        "优先使用 Log4j 日志过滤，必要时回退到标准输出过滤。",
        "适用于 Minecraft 1.20.1 服务端、Forge 47.x 和 Java 17。Immortalers Delight 是可选依赖，"
        "此补丁用于安装了受影响版本的服务端。",
        "停服后将本页的 JAR 放入服务端 `mods/`，替换旧版补丁并完整启动。",
    ),
    "MintControl": (
        "管理 Pixelmon 原生薄荷的使用，按精灵名单、类别、权限、冷却、金币或点券费用及概率应用规则。"
        "允许使用时由 Pixelmon 执行薄荷效果和消耗。",
        "适用于 Minecraft 1.12.2 的 Bukkit/Forge 混合端（如 CatServer）和 Java 8，需要 Pixelmon Reforged 8.x。"
        "可选依赖为 Vault、PlayerPoints 和 PlaceholderAPI。",
        "停服后将本页的 JAR 放入 `plugins/`，完整启动后用 `/mintc status` 检查事件桥及配置路径。"
        "规则配置位于 `plugins/MintControl/config.yml`。",
    ),
    SODA_GUILD: (
        "SodaGuild 4.0.0-rc1 是公会系统重建版的候选版本。公会改用稳定的数字 `guild_id`，改名后继续保留成员、权限、等级和银行记录。"
        "支持创建及加入公会、邀请、成员称号、公会聊天、GUI 和银行。主命令为 `/sodaguild`（别名 `/guild`、`/gh`），"
        "可用 `/sodaguild help` 查看用法、`/guildgui` 打开菜单、`/guildchat <消息>` 发送公会消息。",
        "目标环境为 Minecraft 1.12.2、Bukkit/Spigot 或 CatServer 和 Java 8。默认存储为内置 SQLite。"
        "PlaceholderAPI 用于可选的占位符集成，银行存取需要 Vault 和已注册的经济服务。"
        "已有 v4 MySQL 数据库需要管理员将 MySQL Connector/J 8 加入服务端 JVM 应用类路径，并显式填写 SodaGuild 的 v4 存储配置。",
        "全新安装时停服，将本页的 SodaGuild JAR 放入 `plugins/`，完整启动。"
        "从旧版 Guild 升级时，先停服并备份 `plugins/Guild/` 和原数据库，再移出旧 Guild JAR。首次启动可从受支持的旧目录导入 SQLite 数据并自动备份、迁移 v3 表。"
        "自动迁移仅支持 SQLite。迁移后用 `/sodaguild admin status` 和 `/sodaguild admin dbcheck` 查看状态，再核对公会和成员数据。",
    ),
}


SODA_GUILD_1_0_0_NOTES = (
    "SodaGuild 1.0.0 提供公会玩家面板和服务器管理面板。玩家使用 `/guildgui`，"
    "管理员使用 `/sodaguild admin gui` 查看全服公会并进行带审计的管理操作。",
    "在 `activity.guild-online` 启用在线奖励后，玩家从加入公会开始累计在线时间。"
    "默认每 30 分钟结算一档，每日最多 4 档，每档发放等值 5,000 金币的公会经验。"
    "各档可配置公会经验、金币、原版经验和命令奖励。",
    "适用目标为 Minecraft 1.12.2 和 Java 8。默认使用内置 SQLite，支持配置 MySQL、MariaDB 或 PostgreSQL。"
    "远程库需在服务端 JVM 应用类路径安装对应 JDBC 驱动。管理面板和控制台可生成 YAML 快照，预检后导入独立恢复库。",
    "替换旧插件前请停服并备份配置及数据。自动迁移支持旧版 SQLite 数据，存储结构版本仍为 v4。"
    "安装、驱动和切换存储的步骤见仓库中 SodaGuild 的配置与迁移文档。",
)


def source_verification(commit, hash_name):
    return f"Source commit: `{commit}`. Use `{hash_name}` to verify the JAR."


def render_notes(project, version, commit, hash_name):
    notes = RELEASE_NOTES[project]
    if project == SODA_GUILD and version == "1.0.1":
        notes = (
            "SodaGuild 1.0.1 修复管理面板关闭背包后输入等级或经验无效的问题。"
            "公会资料、成员和等级的编辑会校验原页面版本，防止过期操作覆盖其他管理员的修改。",
            "在线奖励策略发生变化时，不再静默跳过不匹配的待发项，管理员可通过对账页核对。"
            "对账按数据库记录分页，不再仅显示每种状态的前 1,000 条。",
            "Pixelmon 8.4.2 的牧场蛋加成支持累计不足一周期的奖励，改进场外技能冷却兼容性。"
            "通过 `/sodaguild admin buff status` 查看运行状态、事件命中次数和异常。",
            "升级前停服并备份数据库与配置，替换原插件 JAR 后启动。沿用 v4 存储结构与现有配置，"
            "Pixelmon 仍需在 `buff.yml` 中同时开启总开关和所需分项。",
        )
        verification = "本版为 Java 8 预发布。自动化测试与隔离事件验证不能替代完整 CatServer 实服验收。"
    elif project == SODA_GUILD and version == "1.0.0":
        notes = SODA_GUILD_1_0_0_NOTES
        verification = (
            "GitHub Actions 校验构建、自动化测试、JAR 元数据及 Java 字节码。"
            "MySQL、MariaDB 和 PostgreSQL 的基础持久层已通过真实隔离库检查。"
            "CatServer 实服上的启动、图形操作和经济桥接仍待验收。"
        )
    elif project == SODA_GUILD:
        verification = (
            "GitHub Actions 已通过 Maven 构建与自动化测试，校验了 JAR 元数据、Java 字节码和打包内容。"
            "真实服务端上的启动与重启、迁移、GUI、Vault、PlaceholderAPI 和 MySQL 验收仍待完成。"
        )
    else:
        verification = (
            "GitHub Actions verified the build, JAR metadata, Java bytecode and contents. "
            "Server startup and gameplay validation are pending."
        )
    return "\n\n".join((
        *notes,
        verification,
        source_verification(commit, hash_name),
    )) + "\n"


def main():
    parser = argparse.ArgumentParser(description="Render a project Release body without contacting GitHub")
    parser.add_argument("project", choices=PROJECTS)
    parser.add_argument("commit", help="Full source commit SHA recorded by the release")
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        parser.error("commit must be a full lowercase Git SHA")
    version, jar = declaration(args.project)
    sys.stdout.buffer.write(render_notes(args.project, version, args.commit, jar + ".sha256").encode("utf-8"))


if __name__ == "__main__":
    main()
