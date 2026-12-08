import argparse
import re
import sys

from projects import PROJECTS, declaration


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
}


def source_verification(commit, hash_name):
    return f"Source commit: `{commit}`. Use `{hash_name}` to verify the JAR."


def render_notes(project, commit, hash_name):
    return "\n\n".join((
        *RELEASE_NOTES[project],
        "GitHub Actions verified the build, JAR metadata, Java bytecode and contents. "
        "Server startup and gameplay validation are pending.",
        source_verification(commit, hash_name),
    )) + "\n"


def main():
    parser = argparse.ArgumentParser(description="Render a project Release body without contacting GitHub")
    parser.add_argument("project", choices=PROJECTS)
    parser.add_argument("commit", help="Full source commit SHA recorded by the release")
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        parser.error("commit must be a full lowercase Git SHA")
    _, jar = declaration(args.project)
    sys.stdout.buffer.write(render_notes(args.project, args.commit, jar + ".sha256").encode("utf-8"))


if __name__ == "__main__":
    main()
