package com.guild.bukkit.gui.admin;

import com.guild.bukkit.GuildFeatures;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.gui.GuildGuiIcons;
import com.guild.bukkit.gui.GuildGuiInput;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.GuildBuffService;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import com.guild.core.Guild;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.core.LegacyColorCodec;
import com.guild.persistence.IntegrityReport;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Server-level guild administration panel.
 *
 * <p>Everything on this panel is driven by a typed {@link GuildAdminInventoryHolder}:
 * no click, page or target is ever recovered from an inventory title, an item name or
 * lore, and no click dispatches a command string. The panel is aimed at holders of a
 * server-level permission, may be used while the administrator is in no guild at all,
 * and can therefore inspect and change any guild, public or private.</p>
 *
 * <p>Reads come from the committed {@link BukkitGuildService} cache. Every write goes
 * through {@link GuildAdminGateway} or an existing typed {@link AsyncGuildOperations}
 * call, so the panel shares one authorization and one write path with the commands.
 * The gateway also supplies the persisted {@code updated_at} value a confirmation page
 * displays: a change committed by somebody else since that page opened is rejected and
 * the page is refreshed instead of overwriting the newer value.</p>
 *
 * <p>Text input reuses the plugin's single {@link GuildGuiInput} session store, so a
 * pending prompt can be cancelled, times out, and is re-validated on the primary
 * thread before delivery. This class never registers an {@code AsyncPlayerChatEvent}
 * listener and never registers a quit listener: the player panel already owns both.</p>
 *
 * <p>Nothing here grants a privilege or accepts arbitrary console input: the only
 * consequences of a click are typed service calls.</p>
 */
public final class GuildAdminGui implements Listener {
    private static final int LIST_SIZE = 54;
    private static final int LIST_SLOTS = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_SEARCH = 46;
    private static final int SLOT_STATUS = 47;
    /** Page-specific action on the navigation row: refresh on the list, back elsewhere. */
    private static final int SLOT_ACTION = 48;
    private static final int SLOT_PAGE = 49;
    private static final int SLOT_CLOSE = 50;
    private static final int SLOT_INTEGRITY = 51;
    private static final int SLOT_RECONCILE = 52;
    private static final int SLOT_NEXT = 53;

    private static final int SMALL_SIZE = 27;
    private static final int SMALL_BACK = 22;
    private static final int SMALL_CLOSE = 26;
    private static final int CONFIRM_ACCEPT = 11;
    private static final int CONFIRM_CANCEL = 15;

    private static final String PERMISSION_ADMIN = "guild.admin";
    private static final String PERMISSION_VIEW = "guild.admin.view";
    private static final String PERMISSION_EDIT = "guild.admin.edit";
    private static final String PERMISSION_DELETE = "guild.admin.delete";
    private static final String PERMISSION_RECONCILE = "guild.admin.reconcile";
    /** Separate node for snapshot export/preview/import; read-only viewing does not imply it. */
    private static final String PERMISSION_STORAGE = "guild.admin.storage";

    private static final DateTimeFormatter STAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    /**
     * Mute deadline used by the "toggle mute" button. The audited store records a deadline
     * rather than a flag, so muting sets one far in the future and unmuting writes {@code 0}.
     */
    private static final long PERMANENT_MUTE_UNTIL = 4102444800000L; // 2100-01-01T00:00:00Z

    /** Shown whenever a page rendered from an older {@code updated_at} tries to submit. */
    private static final String STALE_PAGE = "该页面打开后公会已被修改，已刷新，请重新核对后再操作。";

    /** Which audited member call a pending change maps to. */
    private enum MemberKind {
        KICK, ROLE, MUTE, TRANSFER
    }

    private final JavaPlugin plugin;
    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final MessageService messages;
    private final GuildFeatures features;
    private final GuildGuiInput input;
    private final GuildUpgradeRules upgradeRules;
    private final GuildBuffService buffs;
    private final GuildAdminGateway gateway;

    /** Last read-only integrity result; kept only for display, never for repair. */
    private volatile IntegrityReport lastReport;
    private volatile long lastReportAt;
    /** Last storage description shown on the status page. */
    private volatile GuildAdminGateway.StorageSummary lastStorage;
    /** Snapshot callbacks wired by the plugin; {@code null} keeps the storage pages explained and inert. */
    private volatile GuildStorageActions storageActions;

    public GuildAdminGui(JavaPlugin plugin, BukkitGuildService service, AsyncGuildOperations operations,
                         MessageService messages, GuildFeatures features, GuildGuiInput input,
                         GuildUpgradeRules upgradeRules, GuildBuffService buffs, GuildAdminGateway gateway) {
        if (plugin == null) throw new NullPointerException("plugin");
        if (service == null) throw new NullPointerException("service");
        if (operations == null) throw new NullPointerException("operations");
        if (messages == null) throw new NullPointerException("messages");
        if (features == null) throw new NullPointerException("features");
        if (input == null) throw new NullPointerException("input");
        this.plugin = plugin;
        this.service = service;
        this.operations = operations;
        this.messages = messages;
        this.features = features;
        this.input = input;
        this.upgradeRules = upgradeRules;
        this.buffs = buffs;
        this.gateway = gateway;
    }

    // ------------------------------------------------------------------- entry

    /** {@code /sodaguild admin gui}: the server-wide guild list. */
    public void open(Player player) {
        if (player == null) return;
        if (!features.isGuiEnabled()) {
            messages.send(player, "error.feature-disabled");
            return;
        }
        if (!canView(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        openList(player, "", 0);
    }

    // -------------------------------------------------------------------- list

    private void openList(Player player, String query, int index) {
        if (!canView(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        List<GuildView> all = safeList();
        if (all == null) {
            messages.send(player, "error.storage");
            return;
        }
        List<GuildView> matched = GuildAdminQuery.select(all, query);
        int pages = GuildAdminQuery.pageCount(matched.size(), LIST_SLOTS);
        int page = GuildAdminQuery.clamp(index, pages);
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.list(player.getUniqueId(), query, page);
        Inventory inventory = create(holder, LIST_SIZE, "&c管理面板 · 公会列表");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<GuildView> pageItems = GuildAdminQuery.slice(matched, page, LIST_SLOTS);
        for (int position = 0; position < pageItems.size(); position++) {
            GuildView guild = pageItems.get(position);
            holder.setGuild(position, guild.getId());
            inventory.setItem(position, guildItem(guild));
        }
        if (pageItems.isEmpty()) {
            inventory.setItem(13, GuildGuiIcons.unavailable("&7没有匹配的公会",
                    query.isEmpty() ? "&7服务器当前没有任何公会" : "&7搜索条件: &f" + query,
                    "&7点击 搜索 重新输入"));
        }
        inventory.setItem(SLOT_SEARCH, GuildGuiIcons.button(Material.COMPASS, "&e搜索公会",
                "&7按公会 ID 或名称搜索",
                "&7包含非公开公会",
                query.isEmpty() ? "&7当前: &f全部" : "&7当前: &f" + query));
        inventory.setItem(SLOT_STATUS, GuildGuiIcons.button(Material.REDSTONE_BLOCK, "&c服务器状态",
                "&7存储刷新 / BUFF 重载",
                "&7只读完整性报告"));
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.WATCH, "&e刷新列表",
                "&7重新读取已提交的公会缓存"));
        inventory.setItem(SLOT_INTEGRITY, GuildGuiIcons.button(Material.BOOK, "&e完整性报告",
                "&7只读数据库检查",
                "&7不做任何修复"));
        inventory.setItem(SLOT_RECONCILE, GuildGuiIcons.button(Material.CHEST, "&e活动对账",
                "&7待发 / 失败 / 结果待核对"));
        navigation(inventory, page, pages, matched.size());
        show(player, inventory);
    }

    private ItemStack guildItem(GuildView guild) {
        return GuildGuiIcons.item(Material.BOOK, 1, (short) 0, "&f" + guild.getName(), toLore(lines(
                "&7ID: &f" + guild.getId(),
                "&7标签: " + emptyTo(guild.getTagDisplay(), "&7无"),
                "&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience(),
                "&7成员: &f" + guild.getMemberCount(),
                "&7会长: &f" + displayName(guild.getOwnerId()),
                "&7可见性: " + (guild.isPublicGuild() ? "&a公开" : "&c私有"),
                "&e点击查看完整详情")));
    }

    // ------------------------------------------------------------------ detail

    private void openDetail(Player player, long guildId) {
        if (!canView(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        GuildAdminGateway.Timestamps stamps = timestamps(guildId);
        long version = stamps == null ? 0L : stamps.getUpdatedAt();
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.guild(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.DETAIL, guildId).withVersion(version);
        Inventory inventory = create(holder, LIST_SIZE, "&c管理面板 · " + guild.getNamePlain());
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.BOOK, 1, (short) 0, "&e" + guild.getName(), toLore(lines(
                "&7ID: &f" + guild.getId(),
                "&7标签: " + emptyTo(guild.getTagDisplay(), "&7无"),
                "&7标签颜色: &f" + emptyTo(guild.getTagColor(), "未单独设置"),
                "&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience(),
                "&7升级门槛: &f" + requiredExperience(guild.getLevel()),
                "&7等级上限: &f" + maxLevel()))));
        inventory.setItem(10, GuildGuiIcons.item(Material.NAME_TAG, 1, (short) 0, "&e归属与时间", toLore(lines(
                "&7会长: &f" + displayName(guild.getOwnerId()),
                "&7会长 UUID: &f" + guild.getOwnerId(),
                "&7公开状态: " + (guild.isPublicGuild() ? "&a公开" : "&c私有"),
                "&7创建时间: &f" + formatStamp(stamps, true),
                "&7最后更新: &f" + formatStamp(stamps, false)))));
        inventory.setItem(12, GuildGuiIcons.item(Material.SKULL_ITEM, 1, (short) 3, "&e成员", toLore(lines(
                "&7人数: &f" + guild.getMemberCount() + " &7上限: &f" + memberLimit(guild),
                "&7在线: &f" + onlineCount(guild),
                "&e点击查看成员列表"))));
        inventory.setItem(14, GuildGuiIcons.item(Material.GOLD_INGOT, 1, (short) 0, "&e银行", toLore(lines(
                "&7余额: &f" + guild.getBankBalance(),
                "&7资金操作仍需在玩家面板或命令中完成"))));
        inventory.setItem(16, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e内部权限",
                toLore(permissionLines(guildId))));
        inventory.setItem(18, GuildGuiIcons.item(Material.SIGN, 1, (short) 0, "&e公告",
                toLore(wrap(guild.getMotd()))));
        inventory.setItem(20, GuildGuiIcons.item(Material.ENDER_CHEST, 1, (short) 0, "&e存储版本", toLore(lines(
                "&7updated_at: &f" + (stamps == null ? "未知" : String.valueOf(stamps.getUpdatedAt())),
                "&7确认页会以该版本做并发校验"))));

        inventory.setItem(SLOT_PREV, GuildGuiIcons.button(Material.ARROW, "&e返回列表", "&7返回公会列表"));
        inventory.setItem(SLOT_SEARCH, GuildGuiIcons.button(Material.SKULL_ITEM, "&e成员列表",
                "&7职位 / 贡献 / 称号 / 禁言", "&e点击打开"));
        inventory.setItem(SLOT_STATUS, GuildGuiIcons.button(Material.ANVIL, "&e等级与经验",
                "&7设置等级、设置或增减经验",
                "&7变更前后对比确认"));
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.NAME_TAG, "&e资料编辑",
                "&7名称 / 标签 / 标签颜色 / 公告 / 公开状态"));
        inventory.setItem(SLOT_PAGE, GuildGuiIcons.button(Material.PAPER, "&7公会 ID &f" + guild.getId(),
                "&7成员 &f" + guild.getMemberCount() + " &7等级 &f" + guild.getLevel()));
        inventory.setItem(51, GuildGuiIcons.button(Material.TNT, "&c删除公会",
                "&7需要输入公会 ID 二次确认",
                "&7保存删除快照并取消待发奖励",
                canDelete(player) ? "&e点击进入确认页" : "&c缺少 guild.admin.delete"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        inventory.setItem(SLOT_NEXT, GuildGuiIcons.button(Material.WATCH, "&e刷新详情",
                "&7重新读取该公会已提交数据"));
        show(player, inventory);
    }

    // ----------------------------------------------------------------- members

    private void openMembers(Player player, long guildId, int index) {
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        List<GuildView.MemberView> members = sortedMembers(guild);
        int pages = GuildAdminQuery.pageCount(members.size(), LIST_SLOTS);
        int page = GuildAdminQuery.clamp(index, pages);
        GuildAdminGateway.Timestamps stamps = timestamps(guildId);
        long version = stamps == null ? 0L : stamps.getUpdatedAt();
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.guild(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.MEMBERS, guildId).withVersion(version).atIndex(page);
        Inventory inventory = create(holder, LIST_SIZE, "&c成员 · " + guild.getNamePlain());
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<GuildView.MemberView> pageItems = GuildAdminQuery.slice(members, page, LIST_SLOTS);
        for (int position = 0; position < pageItems.size(); position++) {
            GuildView.MemberView member = pageItems.get(position);
            holder.setMember(position, member.getPlayerId());
            inventory.setItem(position, memberItem(member));
        }
        if (pageItems.isEmpty()) {
            inventory.setItem(13, GuildGuiIcons.unavailable("&7该公会没有成员"));
        }
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回详情"));
        navigation(inventory, page, pages, members.size());
        show(player, inventory);
    }

    private ItemStack memberItem(GuildView.MemberView member) {
        return GuildGuiIcons.item(Material.SKULL_ITEM, 1, (short) 3,
                "&f" + member.getDisplayName(displayName(member.getPlayerId())), toLore(lines(
                        "&7UUID: &f" + member.getPlayerId(),
                        "&7职位: &f" + member.getRole(),
                        "&7称号: &f" + emptyTo(member.getTitlePlain(), "无"),
                        "&7昵称: &f" + emptyTo(member.getNickname(), "无"),
                        "&7贡献: &f" + member.getContribution() + " &7今日: &f" + member.getDailyContribution(),
                        "&7禁言: " + (member.isMuted() ? "&c是" : "&a否"),
                        "&7在线: " + (isOnline(member.getPlayerId()) ? "&a是" : "&7否"),
                        "&7入会: &f" + formatInstant(member.getJoinedAt()),
                        "&e点击管理该成员")));
    }

    private void openMember(Player player, long guildId, UUID targetId) {
        GuildView guild = safeFind(guildId);
        if (guild == null || targetId == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        GuildView.MemberView member = guild.getMember(targetId);
        if (member == null) {
            messages.send(player, "error.not-found");
            openMembers(player, guildId, 0);
            return;
        }
        GuildAdminGateway.Timestamps memberStamps = timestamps(guildId);
        long memberVersion = memberStamps == null ? 0L : memberStamps.getUpdatedAt();
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.member(player.getUniqueId(), guildId,
                targetId, memberVersion);
        Inventory inventory = create(holder, SMALL_SIZE, "&c成员管理 · " + guild.getNamePlain());
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, memberItem(member));
        inventory.setItem(9, GuildGuiIcons.button(Material.ARROW, "&e提升职位",
                "&7当前: &f" + member.getRole(), "&7MEMBER 到 ADMIN 到 DEPUTY"));
        inventory.setItem(10, GuildGuiIcons.button(Material.ARROW, "&e降低职位",
                "&7不能调整会长", "&7DEPUTY 到 ADMIN 到 MEMBER"));
        inventory.setItem(11, GuildGuiIcons.item(Material.INK_SACK, 1, (short) (member.isMuted() ? 8 : 10),
                "&e切换禁言", toLore(lines("&7当前: " + (member.isMuted() ? "&c已禁言" : "&a未禁言")))));
        inventory.setItem(13, GuildGuiIcons.button(Material.TNT, "&c移出公会",
                "&7从 &f" + guild.getNamePlain() + " &7中移除该成员"));
        inventory.setItem(14, GuildGuiIcons.button(Material.GOLD_HELMET, "&e转让会长",
                "&7需要确认页与操作原因",
                "&7原会长降为副会长"));
        inventory.setItem(15, GuildGuiIcons.button(Material.BOOK, "&e完整公会详情",
                "&7返回该公会详情页"));
        inventory.setItem(SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回成员列表"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    // ------------------------------------------------------------------- level

    private void openLevel(Player player, long guildId, Integer pendingLevel, Long pendingExperience) {
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        GuildAdminGateway.Timestamps stamps = timestamps(guildId);
        long version = stamps == null ? 0L : stamps.getUpdatedAt();
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.guild(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.LEVEL, guildId).withVersion(version)
                .withPending(pendingLevel, pendingExperience);
        Inventory inventory = create(holder, SMALL_SIZE, "&c等级与经验 · " + guild.getNamePlain());
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.EXP_BOTTLE, 1, (short) 0, "&e当前状态", toLore(lines(
                "&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience(),
                "&7升级门槛: &f" + requiredExperience(guild.getLevel()),
                "&7等级范围: &f" + Guild.MIN_LEVEL + " - " + maxLevel(),
                "&7经验下限: &f0"))));
        inventory.setItem(9, GuildGuiIcons.button(Material.ANVIL, "&e设置等级",
                "&7直接设定等级，保留经验与余额"));
        inventory.setItem(10, GuildGuiIcons.button(Material.EXP_BOTTLE, "&e设置经验",
                "&7直接设定经验值，不得为负"));
        inventory.setItem(11, GuildGuiIcons.item(Material.INK_SACK, 1, (short) 10, "&e增加经验",
                toLore(lines("&7输入正数增量"))));
        inventory.setItem(12, GuildGuiIcons.item(Material.INK_SACK, 1, (short) 8, "&e减少经验",
                toLore(lines("&7结果不低于 0"))));
        if (pendingLevel != null || pendingExperience != null) {
            inventory.setItem(15, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e变更预览", toLore(lines(
                    "&7等级: &f" + guild.getLevel() + " &7→ &a" + effectiveLevel(guild, pendingLevel),
                    "&7经验: &f" + guild.getExperience() + " &7→ &a"
                            + effectiveExperience(guild, pendingExperience),
                    "&7确认页会展示完整对比"))));
            inventory.setItem(16, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认并提交",
                    "&7进入确认页"));
            inventory.setItem(17, GuildGuiIcons.button(Material.BARRIER, "&c清除变更"));
        } else {
            inventory.setItem(15, GuildGuiIcons.unavailable("&7尚未选择新值",
                    "&7先设置或增减等级与经验"));
        }
        inventory.setItem(SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回详情"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    // ----------------------------------------------------------------- profile

    private void openProfile(Player player, long guildId) {
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        GuildAdminGateway.Timestamps stamps = timestamps(guildId);
        long version = stamps == null ? 0L : stamps.getUpdatedAt();
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.guild(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.PROFILE, guildId).withVersion(version);
        Inventory inventory = create(holder, SMALL_SIZE, "&c资料编辑 · " + guild.getNamePlain());
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.BOOK, 1, (short) 0, "&e当前资料", toLore(lines(
                "&7名称: &f" + guild.getNamePlain(),
                "&7标签: " + emptyTo(guild.getTagDisplay(), "&7无"),
                "&7标签颜色: &f" + emptyTo(guild.getTagColor(), "未单独设置"),
                "&7公告: &f" + emptyTo(stripMotd(guild.getMotd()), "无")))));
        inventory.setItem(9, GuildGuiIcons.button(Material.NAME_TAG, "&e修改名称"));
        inventory.setItem(10, GuildGuiIcons.button(Material.SIGN, "&e修改标签"));
        inventory.setItem(11, GuildGuiIcons.item(Material.INK_SACK, 1, (short) 14, "&e修改标签颜色",
                toLore(lines("&7输入颜色代码，或 clear 清除"))));
        inventory.setItem(12, GuildGuiIcons.button(Material.PAPER, "&e修改公告"));
        inventory.setItem(14, GuildGuiIcons.button(Material.EYE_OF_ENDER, "&e切换公开状态",
                "&7当前: " + (guild.isPublicGuild() ? "&a公开" : "&c私有")));
        inventory.setItem(SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回详情"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    // ---------------------------------------------------------------- confirm

    private void openConfirm(Player player, long guildId, GuildAdminInventoryHolder.Confirm confirm,
                             Integer pendingLevel, Long pendingExperience, long expectedVersion) {
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        long version = expectedVersion;
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.confirming(player.getUniqueId(), guildId,
                confirm, pendingLevel, pendingExperience, version);
        Inventory inventory = create(holder, SMALL_SIZE, "&c确认操作 · " + guild.getNamePlain());
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.BOOK, 1, (short) 0, "&e目标公会", toLore(lines(
                "&7公会: &f" + guild.getNamePlain(),
                "&7ID: &f" + guild.getId(),
                "&7会长: &f" + displayName(guild.getOwnerId()),
                "&7版本: &f" + version))));
        if (confirm == GuildAdminInventoryHolder.Confirm.LEVEL) {
            inventory.setItem(10, GuildGuiIcons.item(Material.EXP_BOTTLE, 1, (short) 0, "&e变更内容", toLore(lines(
                    "&7等级: &f" + guild.getLevel() + " &7→ &a" + effectiveLevel(guild, pendingLevel),
                    "&7经验: &f" + guild.getExperience() + " &7→ &a"
                            + effectiveExperience(guild, pendingExperience),
                    "&7余额与成员不受影响",
                    "&7不调用 Vault，不改变现有升级费率"))));
            inventory.setItem(12, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e影响范围", toLore(lines(
                    "&7成员数: &f" + guild.getMemberCount() + " &7不受影响",
                    "&7银行余额: &f" + guild.getBankBalance() + " &7不受影响",
                    "&7提交后刷新缓存并通知 BUFF 观察者"))));
        } else {
            inventory.setItem(10, GuildGuiIcons.item(Material.TNT, 1, (short) 0, "&c将被移除的数据", toLore(lines(
                    "&7成员: &f" + guild.getMemberCount() + " &7人",
                    "&7银行余额: &f" + guild.getBankBalance() + " &7不会自动兑付",
                    "&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience()))));
            inventory.setItem(12, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e同事务处理", toLore(lines(
                    "&7写入可供核对的删除快照",
                    "&7取消尚未执行且依赖本公会的奖励",
                    "&7保留独立审计与已结算玩家每日额度"))));
        }
        inventory.setItem(CONFIRM_ACCEPT, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认执行",
                "&7需要填写操作原因",
                confirm == GuildAdminInventoryHolder.Confirm.DELETE
                        ? "&c删除还需输入公会 ID 二次确认" : "&7提交后写入审计记录"));
        inventory.setItem(CONFIRM_CANCEL, GuildGuiIcons.button(Material.BARRIER, "&c取消"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    // ----------------------------------------------------------------- status

    private void openStatus(Player player) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.STATUS);
        Inventory inventory = create(holder, SMALL_SIZE, "&c服务器状态");
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<GuildView> all = safeList();
        int guilds = all == null ? -1 : all.size();
        int members = 0;
        if (all != null) {
            for (GuildView guild : all) {
                members += guild.getMemberCount();
            }
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.REDSTONE_BLOCK, 1, (short) 0, "&eSodaGuild 状态",
                toLore(lines(
                        "&7公会数: &f" + (guilds < 0 ? "存储不可用" : String.valueOf(guilds)),
                        "&7成员总数: &f" + members,
                        "&7BUFF 服务: " + (buffs == null ? "&7未接入" : "&a已接入"),
                        "&7管理写入后端: " + (gateway == null ? "&c未接入（只读）" : "&a已接入")))));
        inventory.setItem(10, GuildGuiIcons.button(Material.CHEST, "&e刷新存储",
                "&7异步刷写仓库缓冲区",
                "&7等价于管理员 flush"));
        inventory.setItem(12, GuildGuiIcons.button(Material.BREWING_STAND_ITEM, "&e重载 BUFF",
                "&7重新读取并校验 buff.yml",
                "&7失败时保留上一份有效配置"));
        inventory.setItem(14, GuildGuiIcons.button(Material.BOOK, "&e完整性报告",
                "&7只读检查，不做修复",
                lastReport == null ? "&7尚未运行" : "&7上次: &f" + formatInstant(lastReportAt)));
        inventory.setItem(16, GuildGuiIcons.button(Material.CHEST, "&e活动对账",
                "&7查询待发 / 失败 / 结果待核对项"));
        GuildAdminGateway.StorageSummary storage = lastStorage;
        inventory.setItem(18, storage == null
                ? GuildGuiIcons.button(Material.HOPPER, "&e存储状态", "&7尚未读取", "&7点击 刷新状态")
                : GuildGuiIcons.item(Material.HOPPER, 1, (short) 0, "&e存储状态", toLore(lines(
                        "&7产品: &f" + storage.getProduct() + " &7方言: &f" + storage.getDialect(),
                        "&7结构版本: &f" + storage.getSchemaVersion(),
                        "&7结构存在: " + (storage.isSchemaPresent() ? "&a是" : "&c否"),
                        "&7空库: " + (storage.isEmpty() ? "&a是" : "&c否")))));
        inventory.setItem(20, GuildGuiIcons.button(Material.WATCH, "&e刷新状态",
                "&7重新读取存储状态"));
        inventory.setItem(6, GuildGuiIcons.button(Material.CHEST, "&e存储快照",
                "&7导出 / 列表 / 只读预检 / 导入",
                storageActions == null ? "&c未接入" : "&e点击打开"));
        inventory.setItem(SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回公会列表"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    private void openIntegrity(Player player, int index) {
        IntegrityReport report = lastReport;
        if (report == null) {
            messages.send(player, "error.not-found");
            openStatus(player);
            return;
        }
        List<String> reportLines = new ArrayList<String>();
        reportLines.add("&7健康: " + (report.isHealthy() ? "&a是" : "&c否"));
        reportLines.add("&7公会: &f" + report.getGuildCount() + " &7成员: &f" + report.getMemberCount()
                + " &7银行: &f" + report.getBankCount());
        if (report.getViolations().isEmpty()) {
            reportLines.add("&a没有发现结构性问题");
        } else {
            reportLines.add("&c发现 " + report.getViolations().size() + " 项问题");
            for (String violation : report.getViolations()) {
                reportLines.add("&7- &f" + violation);
            }
        }
        List<String> wrapped = new ArrayList<String>();
        for (String line : reportLines) {
            wrapped.addAll(wrap(line));
        }
        int pages = GuildAdminQuery.pageCount(wrapped.size(), LIST_SLOTS);
        int page = GuildAdminQuery.clamp(index, pages);
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.INTEGRITY).atIndex(page);
        Inventory inventory = create(holder, LIST_SIZE, "&c完整性报告（只读）");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<String> pageItems = GuildAdminQuery.slice(wrapped, page, LIST_SLOTS);
        for (int position = 0; position < pageItems.size(); position++) {
            inventory.setItem(position, GuildGuiIcons.item(Material.PAPER, 1, (short) 0,
                    "&7第 " + (position + 1 + page * LIST_SLOTS) + " 行", pageItems.get(position)));
        }
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回状态页"));
        navigation(inventory, page, pages, wrapped.size());
        show(player, inventory);
    }

    private void openReconcile(Player player, int index) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (gateway == null) {
            say(player, ChatColor.RED, "活动对账后端未接入。");
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.RECONCILE).atIndex(index);
        Inventory inventory = create(holder, LIST_SIZE, "&c活动对账");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(13, GuildGuiIcons.button(Material.CHEST, "&7正在读取对账数据…"));
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回状态页"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
        loadReconcile(player, index);
    }

    private void loadReconcile(final Player player, final int index) {
        if (gateway == null) return;
        CompletableFuture<GuildAdminGateway.ReconciliationPage> pending;
        try {
            pending = gateway.reconciliation(index, LIST_SLOTS);
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        if (pending == null) {
            messages.send(player, "error.storage");
            return;
        }
        pending.whenComplete((page, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (!stillShowing(player, GuildAdminInventoryHolder.Page.RECONCILE)) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                return;
            }
            renderReconcile(player, index, page);
        }));
    }

    private void renderReconcile(Player player, int index, GuildAdminGateway.ReconciliationPage page) {
        List<GuildAdminGateway.ReconciliationEntry> entries = page == null
                ? new ArrayList<GuildAdminGateway.ReconciliationEntry>() : page.getEntries();
        int total = page == null ? 0 : page.getTotal();
        int pages = GuildAdminQuery.pageCount(total, LIST_SLOTS);
        int current = GuildAdminQuery.clamp(index, pages);
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.RECONCILE).atIndex(current);
        Inventory inventory = create(holder, LIST_SIZE, "&c活动对账");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        for (int position = 0; position < entries.size() && position < LIST_SLOTS; position++) {
            GuildAdminGateway.ReconciliationEntry entry = entries.get(position);
            List<String> lore = lines(
                    "&7玩家: &f" + entry.getPlayerId(),
                    "&7公会 ID: &f" + entry.getGuildId(),
                    "&7日期: &f" + entry.getDate() + " &7档位: &f" + entry.getTier(),
                    "&7类型: &f" + entry.getType() + " &7数量: &f" + entry.getAmount(),
                    "&7状态: " + stateColor(entry.getState()) + entry.getState(),
                    "&7尝试: &f" + entry.getAttempts(),
                    entry.getDetail().isEmpty() ? "&7无附加说明" : "&7说明: &f" + entry.getDetail());
            if (entry.needsReconciliation()) {
                lore.add("&c需要人工核对，不会自动重放");
            }
            inventory.setItem(position, GuildGuiIcons.item(Material.PAPER, 1, (short) 0,
                    "&f" + entry.getState() + " · " + entry.getDate(), toLore(lore)));
        }
        if (entries.isEmpty()) {
            inventory.setItem(13, GuildGuiIcons.item(Material.EMERALD, 1, (short) 0, "&a没有待处理项",
                    toLore(lines("&7待发、失败与结果待核对项均为空"))));
        }
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回状态页"));
        navigation(inventory, current, pages, total);
        show(player, inventory);
    }

    // ----------------------------------------------------------------- storage

    /** Wires the snapshot export/preview/import callbacks; may be called after construction. */
    public void setStorageActions(GuildStorageActions actions) {
        this.storageActions = actions;
    }

    private void openStorage(Player player) {
        if (!canStorage(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (storageActions == null) {
            say(player, ChatColor.RED, "存储快照后端未接入。");
            openStatus(player);
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.STORAGE);
        Inventory inventory = create(holder, LIST_SIZE, "&c存储快照");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(13, GuildGuiIcons.button(Material.CHEST, "&7正在读取快照列表…"));
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.EMERALD, "&e导出新快照",
                "&7写入受控目录", "&7导出后可用于人工拷贝"));
        inventory.setItem(SLOT_SEARCH, GuildGuiIcons.button(Material.ARROW, "&e返回状态页"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
        loadSnapshotList(player, 0);
    }

    private void loadSnapshotList(final Player player, final int index) {
        if (storageActions == null) return;
        CompletableFuture<List<String>> pending;
        try {
            pending = storageActions.list();
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        if (pending == null) {
            messages.send(player, "error.storage");
            return;
        }
        pending.whenComplete((files, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (!stillShowing(player, GuildAdminInventoryHolder.Page.STORAGE)) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                return;
            }
            renderStorage(player, files, index);
        }));
    }

    private void renderStorage(Player player, List<String> files, int index) {
        List<String> names = files == null ? new ArrayList<String>() : files;
        int pages = GuildAdminQuery.pageCount(names.size(), LIST_SLOTS);
        int page = GuildAdminQuery.clamp(index, pages);
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.root(player.getUniqueId(),
                GuildAdminInventoryHolder.Page.STORAGE).atIndex(page);
        Inventory inventory = create(holder, LIST_SIZE, "&c存储快照");
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<String> pageItems = GuildAdminQuery.slice(names, page, LIST_SLOTS);
        for (int position = 0; position < pageItems.size(); position++) {
            String fileName = pageItems.get(position);
            holder.setValue(position, fileName);
            inventory.setItem(position, GuildGuiIcons.item(Material.MAP, 1, (short) 0, "&f" + fileName,
                    toLore(lines("&7点击查看只读预检", "&7导入前必须先预检"))));
        }
        if (pageItems.isEmpty()) {
            inventory.setItem(13, GuildGuiIcons.unavailable("&7受控目录中还没有快照",
                    "&7点击 导出新快照 生成一份"));
        }
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.EMERALD, "&e导出新快照",
                "&7写入受控目录", "&7导出后可用于人工拷贝"));
        inventory.setItem(SLOT_SEARCH, GuildGuiIcons.button(Material.ARROW, "&e返回状态页"));
        navigation(inventory, page, pages, names.size());
        show(player, inventory);
    }

    private void openSnapshot(Player player, String fileName, int index) {
        if (!canStorage(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (storageActions == null || fileName == null || fileName.isEmpty()) {
            say(player, ChatColor.RED, "存储快照后端未接入。");
            openStatus(player);
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.snapshot(player.getUniqueId(), fileName, index);
        Inventory inventory = create(holder, LIST_SIZE, "&c快照预检 · " + fileName);
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(13, GuildGuiIcons.button(Material.MAP, "&7正在预检…"));
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回快照列表"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
        loadSnapshotPreview(player, fileName, index);
    }

    private void loadSnapshotPreview(final Player player, final String fileName, final int index) {
        if (storageActions == null) return;
        CompletableFuture<GuildStorageActions.Preview> pending;
        try {
            pending = storageActions.preview(fileName);
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        if (pending == null) {
            messages.send(player, "error.storage");
            return;
        }
        pending.whenComplete((preview, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (!stillShowing(player, GuildAdminInventoryHolder.Page.SNAPSHOT)) return;
            if (failure != null) {
                say(player, ChatColor.RED, "预检失败：" + describe(failure));
                return;
            }
            renderSnapshot(player, fileName, preview, index);
        }));
    }

    private void renderSnapshot(Player player, String fileName, GuildStorageActions.Preview preview, int index) {
        List<String> details = new ArrayList<String>();
        details.add("&7文件: &f" + fileName);
        details.add("&7可装载: " + (preview != null && preview.isLoadable() ? "&a是" : "&c否"));
        if (preview != null && !preview.getDigest().isEmpty()) {
            details.add("&7摘要: &f" + preview.getDigest());
        }
        if (preview != null) {
            for (String count : preview.getCounts()) {
                details.add("&7数据: &f" + count);
            }
            for (String conflict : preview.getConflicts()) {
                details.add("&c冲突: &f" + conflict);
            }
            for (String warning : preview.getWarnings()) {
                details.add("&e提示: &f" + warning);
            }
        }
        List<String> wrapped = new ArrayList<String>();
        for (String line : details) {
            wrapped.addAll(wrap(line));
        }
        int pages = GuildAdminQuery.pageCount(wrapped.size(), LIST_SLOTS);
        int page = GuildAdminQuery.clamp(index, pages);
        // The digest must be part of the holder BEFORE it is bound to the inventory,
        // otherwise the confirmation page would receive an empty digest.
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.snapshot(player.getUniqueId(), fileName, page)
                .withExpectedDigest(preview != null && preview.isLoadable() ? preview.getDigest() : "");
        Inventory inventory = create(holder, LIST_SIZE, "&c快照预检 · " + fileName);
        for (int slot = 0; slot < LIST_SLOTS; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        List<String> pageItems = GuildAdminQuery.slice(wrapped, page, LIST_SLOTS);
        for (int position = 0; position < pageItems.size(); position++) {
            inventory.setItem(position, GuildGuiIcons.item(Material.PAPER, 1, (short) 0,
                    "&7第 " + (position + 1 + page * LIST_SLOTS) + " 行", pageItems.get(position)));
        }
        boolean loadable = preview != null && preview.isLoadable();
        if (loadable) {
            inventory.setItem(SLOT_STATUS, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a导入该快照",
                    "&7只装载到空库", "&7需要再次输入文件名确认"));
        } else {
            inventory.setItem(SLOT_STATUS, GuildGuiIcons.unavailable("&c不可导入",
                    "&7预检未通过，请查看冲突与提示"));
        }
        inventory.setItem(SLOT_ACTION, GuildGuiIcons.button(Material.ARROW, "&e返回快照列表"));
        navigation(inventory, page, pages, wrapped.size());
        show(player, inventory);
    }

    private void requestExport(final Player player) {
        if (!canStorage(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (storageActions == null) {
            say(player, ChatColor.RED, "存储快照后端未接入。");
            return;
        }
        CompletableFuture<GuildStorageActions.ExportResult> pending;
        try {
            pending = storageActions.export(null);
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((result, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, "导出失败：" + describe(failure));
                return;
            }
            say(player, ChatColor.GREEN, "快照已生成: " + result.getFileName());
            if (!result.getSha256().isEmpty()) {
                say(player, ChatColor.GRAY, "SHA-256: " + result.getSha256());
            }
            for (String count : result.getCounts()) {
                say(player, ChatColor.GRAY, count);
            }
            for (String warning : result.getWarnings()) {
                say(player, ChatColor.YELLOW, warning);
            }
            if (stillShowing(player, GuildAdminInventoryHolder.Page.STORAGE)) loadSnapshotList(player, 0);
        }));
    }

    private void clickStorage(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case SLOT_ACTION: requestExport(player); return;
            case SLOT_SEARCH: openStatus(player); return;
            case SLOT_PREV: loadSnapshotList(player, holder.getIndex() - 1); return;
            case SLOT_NEXT: loadSnapshotList(player, holder.getIndex() + 1); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
        String fileName = holder.getValue(slot);
        if (fileName != null) openSnapshot(player, fileName, 0);
    }

    private void clickSnapshot(Player player, GuildAdminInventoryHolder holder, int slot) {
        String fileName = holder.getSubject();
        switch (slot) {
            case SLOT_STATUS:
                if (!holder.getExpectedDigest().isEmpty()) openImportConfirm(player, fileName, holder.getExpectedDigest());
                return;
            case SLOT_ACTION: openStorage(player); return;
            case SLOT_PREV: openSnapshot(player, fileName, holder.getIndex() - 1); return;
            case SLOT_NEXT: openSnapshot(player, fileName, holder.getIndex() + 1); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    // ------------------------------------------------------------------ clicks

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof GuildAdminInventoryHolder)) return;
        // Every interaction with the admin panel is cancelled: no dragging, shift-click,
        // number-key swap or collection can move items into or out of the menu.
        event.setCancelled(true);
        GuildAdminInventoryHolder holder =
                (GuildAdminInventoryHolder) event.getView().getTopInventory().getHolder();
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) return;
        Player player = (Player) event.getWhoClicked();
        if (!holder.getViewerId().equals(player.getUniqueId())) return;
        try {
            dispatch(player, holder, event.getRawSlot());
        } catch (GuildServiceException exception) {
            player.closeInventory();
            say(player, ChatColor.RED, exception.getMessage());
        } catch (IllegalArgumentException exception) {
            say(player, ChatColor.RED, exception.getMessage());
        } catch (RuntimeException exception) {
            player.closeInventory();
            messages.send(player, "error.storage");
        }
    }

    /** Blocks every drag that would touch the admin panel. */
    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GuildAdminInventoryHolder) {
            event.setCancelled(true);
        }
    }

    private void dispatch(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (holder.getPage()) {
            case LIST: clickList(player, holder, slot); break;
            case DETAIL: clickDetail(player, holder, slot); break;
            case MEMBERS: clickMembers(player, holder, slot); break;
            case MEMBER: clickMember(player, holder, slot); break;
            case LEVEL: clickLevel(player, holder, slot); break;
            case PROFILE: clickProfile(player, holder, slot); break;
            case CONFIRM: clickConfirm(player, holder, slot); break;
            case STATUS: clickStatus(player, holder, slot); break;
            case INTEGRITY: clickIntegrity(player, holder, slot); break;
            case RECONCILE: clickReconcile(player, holder, slot); break;
            case STORAGE: clickStorage(player, holder, slot); break;
            case SNAPSHOT: clickSnapshot(player, holder, slot); break;
            default: break;
        }
    }

    private void clickList(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case SLOT_SEARCH: requestSearch(player); return;
            case SLOT_STATUS: openStatus(player); return;
            case SLOT_ACTION: openList(player, holder.getQuery(), holder.getIndex()); return;
            case SLOT_INTEGRITY: runIntegrity(player); return;
            case SLOT_RECONCILE: openReconcile(player, 0); return;
            case SLOT_PREV: openList(player, holder.getQuery(), holder.getIndex() - 1); return;
            case SLOT_NEXT: openList(player, holder.getQuery(), holder.getIndex() + 1); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
        Long guildId = holder.getGuild(slot);
        if (guildId != null) openDetail(player, guildId.longValue());
    }

    private void clickDetail(Player player, GuildAdminInventoryHolder holder, int slot) {
        long guildId = holder.getGuildId();
        switch (slot) {
            case 12:
            case SLOT_SEARCH: openMembers(player, guildId, 0); return;
            case SLOT_STATUS: openLevel(player, guildId, null, null); return;
            case SLOT_ACTION: openProfile(player, guildId); return;
            case 51:
                if (!canDelete(player)) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                openConfirm(player, guildId, GuildAdminInventoryHolder.Confirm.DELETE, null, null,
                        holder.getVersion());
                return;
            case SLOT_PREV: openList(player, "", 0); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            case SLOT_NEXT: openDetail(player, guildId); return;
            default: break;
        }
    }

    private void clickMembers(Player player, GuildAdminInventoryHolder holder, int slot) {
        long guildId = holder.getGuildId();
        switch (slot) {
            case SLOT_PREV: openMembers(player, guildId, holder.getIndex() - 1); return;
            case SLOT_NEXT: openMembers(player, guildId, holder.getIndex() + 1); return;
            case SLOT_ACTION: openDetail(player, guildId); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
        UUID targetId = holder.getMember(slot);
        if (targetId != null) openMember(player, guildId, targetId);
    }

    private void clickMember(final Player player, GuildAdminInventoryHolder holder, int slot) {
        final long guildId = holder.getGuildId();
        final UUID targetId = holder.getTargetId();
        switch (slot) {
            case SMALL_BACK: openMembers(player, guildId, 0); return;
            case SMALL_CLOSE: player.closeInventory(); return;
            default: break;
        }
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        final GuildView.MemberView member = guild.getMember(targetId);
        if (member == null) {
            messages.send(player, "error.not-found");
            openMembers(player, guildId, 0);
            return;
        }
        if (!matchesVersion(guildId, holder.getVersion())) {
            say(player, ChatColor.RED, STALE_PAGE);
            openMember(player, guildId, targetId);
            return;
        }
        GuildRole current = parseRole(member.getRole());
        switch (slot) {
            case 9: {
                GuildRole next = promote(current);
                if (next == null) {
                    say(player, ChatColor.RED, "该职位无法再提升。");
                    return;
                }
                requestMemberChange(player, guildId, targetId, MemberKind.ROLE, next, false, true,
                        holder.getVersion());
                return;
            }
            case 10: {
                GuildRole next = demote(current);
                if (next == null) {
                    say(player, ChatColor.RED, "会长职位不能通过面板调整。");
                    return;
                }
                requestMemberChange(player, guildId, targetId, MemberKind.ROLE, next, false, true,
                        holder.getVersion());
                return;
            }
            case 11:
                requestMemberChange(player, guildId, targetId, MemberKind.MUTE, null, !member.isMuted(), true,
                        holder.getVersion());
                return;
            case 13:
                requestMemberChange(player, guildId, targetId, MemberKind.KICK, null, false, false,
                        holder.getVersion());
                return;
            case 14:
                openTransferConfirm(player, guildId, targetId, holder.getVersion());
                return;
            case 15: openDetail(player, guildId); return;
            default: break;
        }
    }

    /** Asks for the audited reason, then submits one member change against the rendered version. */
    private void requestMemberChange(final Player player, final long guildId, final UUID targetId,
                                     final MemberKind kind, final GuildRole role,
                                     final boolean muted, final boolean backToMember, final long version) {
        if (gateway == null) {
            say(player, ChatColor.RED, "管理写入后端未接入，无法提交成员变更。");
            return;
        }
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (safeFind(guildId) == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        if (!matchesVersion(guildId, version)) {
            say(player, ChatColor.RED, STALE_PAGE);
            openMember(player, guildId, targetId);
            return;
        }
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_REASON, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                GuildView current = safeFind(guildId);
                boolean exists = current != null && current.getMember(targetId) != null;
                if (!admitEdit(viewer, guildId, version, exists, GuildAdminInventoryHolder.Page.MEMBER,
                        targetId)) return;
                CompletableFuture<GuildView> pending;
                try {
                    pending = submitMemberChange(viewer, guildId, targetId, kind, role, muted, version, text);
                } catch (RuntimeException failure) {
                    say(viewer, ChatColor.RED, describe(failure));
                    openMember(viewer, guildId, targetId);
                    return;
                }
                pending.whenComplete((view, failure) -> input.runOnPrimaryThread(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) {
                        say(viewer, ChatColor.RED, describe(failure));
                        openMember(viewer, guildId, targetId);
                        return;
                    }
                    say(viewer, ChatColor.GREEN, "成员变更已提交并写入审计。");
                    if (backToMember) {
                        openMember(viewer, guildId, targetId);
                    } else {
                        openMembers(viewer, guildId, 0);
                    }
                }));
            }
        });
    }

    /** One audited member call for the requested kind, bound to the page version it was rendered with. */
    private CompletableFuture<GuildView> submitMemberChange(Player player, long guildId, UUID targetId,
                                                            MemberKind kind, GuildRole role,
                                                            boolean muted, long version, String reason) {
        UUID actorId = player.getUniqueId();
        String actorName = player.getName();
        String targetName = displayName(targetId);
        switch (kind) {
            case ROLE:
                return gateway.setMemberRole(guildId, targetId, targetName, role, version, actorId, actorName, reason);
            case MUTE:
                return gateway.setMemberMuted(guildId, targetId, targetName,
                        muted ? PERMANENT_MUTE_UNTIL : 0L, version, actorId, actorName, reason);
            case TRANSFER:
                return gateway.transferOwnership(guildId, targetId, targetName, version, actorId, actorName, reason);
            default:
                return gateway.kickMember(guildId, targetId, targetName, version, actorId, actorName, reason);
        }
    }

    private void clickLevel(Player player, GuildAdminInventoryHolder holder, int slot) {
        long guildId = holder.getGuildId();
        switch (slot) {
            case 9: requestLevel(player, guildId, holder.getVersion()); return;
            case 10: requestExperience(player, guildId, holder.getVersion()); return;
            case 11: requestDelta(player, guildId, true, holder.getVersion()); return;
            case 12: requestDelta(player, guildId, false, holder.getVersion()); return;
            case 16:
                if (!matchesVersion(guildId, holder.getVersion())) {
                    say(player, ChatColor.RED, STALE_PAGE);
                    openLevel(player, guildId, null, null);
                    return;
                }
                openConfirm(player, guildId, GuildAdminInventoryHolder.Confirm.LEVEL,
                        holder.getPendingLevel(), holder.getPendingExperience(), holder.getVersion());
                return;
            case 17: openLevel(player, guildId, null, null); return;
            case SMALL_BACK: openDetail(player, guildId); return;
            case SMALL_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    private void clickProfile(Player player, GuildAdminInventoryHolder holder, int slot) {
        long guildId = holder.getGuildId();
        switch (slot) {
            case 9: requestProfileText(player, guildId, GuildGuiInput.Purpose.ADMIN_RENAME, holder.getVersion()); return;
            case 10: requestProfileText(player, guildId, GuildGuiInput.Purpose.ADMIN_TAG, holder.getVersion()); return;
            case 11: requestProfileText(player, guildId, GuildGuiInput.Purpose.ADMIN_TAG_COLOR, holder.getVersion()); return;
            case 12: requestProfileText(player, guildId, GuildGuiInput.Purpose.ADMIN_MOTD, holder.getVersion()); return;
            case 14: togglePublic(player, guildId, holder.getVersion()); return;
            case SMALL_BACK: openDetail(player, guildId); return;
            case SMALL_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    private void clickConfirm(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case CONFIRM_ACCEPT:
                if (holder.getConfirm() == GuildAdminInventoryHolder.Confirm.TRANSFER) {
                    acceptTransfer(player, holder);
                } else if (holder.getConfirm() == GuildAdminInventoryHolder.Confirm.IMPORT) {
                    acceptImport(player, holder);
                } else {
                    acceptConfirm(player, holder);
                }
                return;
            case CONFIRM_CANCEL: cancelConfirm(player, holder); return;
            case SMALL_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    /** Asks for the audited reason, then transfers ownership against the rendered version. */
    private void acceptTransfer(final Player player, GuildAdminInventoryHolder holder) {
        final long guildId = holder.getGuildId();
        final UUID targetId = holder.getTargetId();
        final long version = holder.getVersion();
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null || targetId == null || guild.getMember(targetId) == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        if (!matchesVersion(guildId, version)) {
            say(player, ChatColor.RED, STALE_PAGE);
            openTransferConfirm(player, guildId, targetId, currentVersion(guildId));
            return;
        }
        if (gateway == null) {
            say(player, ChatColor.RED, "管理写入后端未接入，无法转让会长。");
            return;
        }
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_REASON, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!canEdit(viewer)) {
                    messages.send(viewer, "error.no-permission");
                    return;
                }
                GuildView current = safeFind(guildId);
                if (current == null || targetId == null || current.getMember(targetId) == null) {
                    messages.send(viewer, "error.not-found");
                    openList(viewer, "", 0);
                    return;
                }
                if (!matchesVersion(guildId, version)) {
                    say(viewer, ChatColor.RED, STALE_PAGE);
                    openTransferConfirm(viewer, guildId, targetId, currentVersion(guildId));
                    return;
                }
                CompletableFuture<GuildView> pending;
                try {
                    pending = gateway.transferOwnership(guildId, targetId, displayName(targetId), version,
                            viewer.getUniqueId(), viewer.getName(), text);
                } catch (RuntimeException failure) {
                    say(viewer, ChatColor.RED, describe(failure));
                    openDetail(viewer, guildId);
                    return;
                }
                pending.whenComplete((view, failure) -> input.runOnPrimaryThread(() -> {
                    if (!viewer.isOnline()) return;
                    if (failure != null) {
                        say(viewer, ChatColor.RED, describe(failure));
                        openDetail(viewer, guildId);
                        return;
                    }
                    say(viewer, ChatColor.GREEN, "会长已转让并写入审计。");
                    openDetail(viewer, guildId);
                }));
            }
        });
    }

    /** Requires the exact snapshot file name to be retyped, then imports with the previewed digest. */
    private void acceptImport(final Player player, GuildAdminInventoryHolder holder) {
        final String fileName = holder.getSubject();
        final String digest = holder.getExpectedDigest();
        if (!canStorage(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (storageActions == null || fileName.isEmpty()) {
            say(player, ChatColor.RED, "存储快照后端未接入。");
            return;
        }
        say(player, ChatColor.YELLOW, "请再次输入完整快照文件名 " + fileName + " 以确认导入；输入其他内容将取消。");
        final GuildStorageActions actions = storageActions;
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_IMPORT_CONFIRM, 0L, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!canStorage(viewer)) {
                    messages.send(viewer, "error.no-permission");
                    return;
                }
                if (!fileName.equals(text.trim())) {
                    say(viewer, ChatColor.RED, "文件名不匹配，已取消导入。");
                    openSnapshot(viewer, fileName, 0);
                    return;
                }
                // Chat consumes a single-use session after the confirmation inventory has closed.
                if (storageActions != actions || !digest.matches("[0-9a-f]{64}")
                        || !session.getViewerId().equals(viewer.getUniqueId())) {
                    say(viewer, ChatColor.RED, "快照确认页已失效，请重新预检后再导入。");
                    openStorage(viewer);
                    return;
                }
                CompletableFuture<GuildStorageActions.ImportResult> pending;
                try {
                    pending = actions.importSnapshot(fileName, digest);
                } catch (RuntimeException failure) {
                    say(viewer, ChatColor.RED, describe(failure));
                    return;
                }
                pending.whenComplete((result, failure) -> input.runOnPrimaryThread(() -> {
                    if (!viewer.isOnline() || !canStorage(viewer)) return;
                    if (failure != null) {
                        say(viewer, ChatColor.RED, "导入失败：" + describe(failure));
                        openStorage(viewer);
                        return;
                    }
                    say(viewer, ChatColor.GREEN, "导入完成，摘要 " + result.getDigest() + "。");
                    for (String line : result.getCounts()) {
                        say(viewer, ChatColor.GRAY, line);
                    }
                    for (String warning : result.getWarnings()) {
                        say(viewer, ChatColor.YELLOW, warning);
                    }
                    openStorage(viewer);
                }));
            }
        });
    }

    /** Confirmation page for promoting one member to guild owner. */
    private void openTransferConfirm(Player player, long guildId, UUID targetId, long version) {
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        GuildView.MemberView member = guild.getMember(targetId);
        if (member == null) {
            messages.send(player, "error.not-found");
            openMembers(player, guildId, 0);
            return;
        }
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.confirmingMember(player.getUniqueId(),
                guildId, targetId, GuildAdminInventoryHolder.Confirm.TRANSFER, version);
        Inventory inventory = create(holder, SMALL_SIZE, "&c确认转让会长");
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.GOLD_HELMET, 1, (short) 0, "&e转让会长", toLore(lines(
                "&7公会: &f" + guild.getNamePlain(),
                "&7ID: &f" + guild.getId(),
                "&7当前会长: &f" + displayName(guild.getOwnerId()),
                "&7新会长: &f" + member.getDisplayName(displayName(targetId)),
                "&7版本: &f" + version))));
        inventory.setItem(10, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e影响范围", toLore(lines(
                "&7原会长降为副会长",
                "&7成员与银行数据不变",
                "&7提交后写入审计记录"))));
        inventory.setItem(CONFIRM_ACCEPT, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认转让",
                "&7需要填写操作原因"));
        inventory.setItem(CONFIRM_CANCEL, GuildGuiIcons.button(Material.BARRIER, "&c取消"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    /** Confirmation page for importing one snapshot file, bound to the digest the preview showed. */
    private void openImportConfirm(Player player, String fileName, String digest) {
        if (storageActions == null) {
            say(player, ChatColor.RED, "存储快照后端未接入。");
            return;
        }
        if (!canStorage(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildAdminInventoryHolder holder = GuildAdminInventoryHolder.confirmingImport(player.getUniqueId(), fileName)
                .withExpectedDigest(digest);
        Inventory inventory = create(holder, SMALL_SIZE, "&c确认导入快照");
        for (int slot = 0; slot < SMALL_SIZE; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
        inventory.setItem(4, GuildGuiIcons.item(Material.CHEST, 1, (short) 0, "&e将要导入", toLore(lines(
                "&7文件: &f" + fileName,
                "&7摘要: &f" + (digest == null || digest.isEmpty() ? "未知" : digest),
                "&7目标: &f当前配置的存储",
                "&7只装载到空库，失败整体回滚"))));
        inventory.setItem(10, GuildGuiIcons.item(Material.PAPER, 1, (short) 0, "&e安全约束", toLore(lines(
                "&7不会就地替换已有数据",
                "&7摘要不匹配时拒绝导入",
                "&7文件中的命令字符串不会执行",
                "&7保留原快照与原库"))));
        inventory.setItem(CONFIRM_ACCEPT, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认导入",
                "&7还需输入完整快照文件名"));
        inventory.setItem(CONFIRM_CANCEL, GuildGuiIcons.button(Material.BARRIER, "&c取消"));
        inventory.setItem(SMALL_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
        show(player, inventory);
    }

    private void clickStatus(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case 10: requestFlush(player); return;
            case 12: requestBuffReload(player); return;
            case 14: runIntegrity(player); return;
            case 16: openReconcile(player, 0); return;
            case 20: runStorageStatus(player); return;
            case 6: openStorage(player); return;
            case SMALL_BACK: openList(player, "", 0); return;
            case SMALL_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    private void clickIntegrity(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case SLOT_PREV: openIntegrity(player, holder.getIndex() - 1); return;
            case SLOT_NEXT: openIntegrity(player, holder.getIndex() + 1); return;
            case SLOT_ACTION: openStatus(player); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    private void clickReconcile(Player player, GuildAdminInventoryHolder holder, int slot) {
        switch (slot) {
            case SLOT_PREV: openReconcile(player, holder.getIndex() - 1); return;
            case SLOT_NEXT: openReconcile(player, holder.getIndex() + 1); return;
            case SLOT_ACTION: openStatus(player); return;
            case SLOT_PAGE: return;
            case SLOT_CLOSE: player.closeInventory(); return;
            default: break;
        }
    }

    // ------------------------------------------------------------------- input

    private void requestSearch(final Player player) {
        if (!canView(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_SEARCH, 0L, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!canView(viewer)) {
                    messages.send(viewer, "error.no-permission");
                    return;
                }
                openList(viewer, text, 0);
            }
        });
    }

    private void requestLevel(final Player player, final long guildId, final long version) {
        if (!canBeginEditInput(player, guildId, version, GuildAdminInventoryHolder.Page.LEVEL)) return;
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_SET_LEVEL, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!admitEdit(viewer, guildId, version, safeFind(guildId) != null,
                        GuildAdminInventoryHolder.Page.LEVEL, null)) return;
                Integer level = GuildAdminValues.parseLevel(text, Guild.MIN_LEVEL, maxLevel());
                if (level == null) {
                    say(viewer, ChatColor.RED,
                            "等级必须是 " + Guild.MIN_LEVEL + " 到 " + maxLevel() + " 之间的整数。");
                    openLevel(viewer, guildId, null, null);
                    return;
                }
                openLevel(viewer, guildId, level, null);
            }
        });
    }

    private void requestExperience(final Player player, final long guildId, final long version) {
        if (!canBeginEditInput(player, guildId, version, GuildAdminInventoryHolder.Page.LEVEL)) return;
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_SET_EXPERIENCE, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!admitEdit(viewer, guildId, version, safeFind(guildId) != null,
                        GuildAdminInventoryHolder.Page.LEVEL, null)) return;
                Long experience = GuildAdminValues.parseExperience(text);
                if (experience == null) {
                    say(viewer, ChatColor.RED, "经验必须是不小于 0 的整数。");
                    openLevel(viewer, guildId, null, null);
                    return;
                }
                openLevel(viewer, guildId, null, experience);
            }
        });
    }

    private void requestDelta(final Player player, final long guildId, final boolean increase,
                              final long version) {
        if (!canBeginEditInput(player, guildId, version, GuildAdminInventoryHolder.Page.LEVEL)) return;
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_ADJUST_EXPERIENCE, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                GuildView guild = safeFind(guildId);
                if (!admitEdit(viewer, guildId, version, guild != null,
                        GuildAdminInventoryHolder.Page.LEVEL, null)) return;
                Long delta = GuildAdminValues.parseDelta(text);
                if (delta == null) {
                    say(viewer, ChatColor.RED, "请输入不为 0 的整数增量。");
                    openLevel(viewer, guildId, null, null);
                    return;
                }
                long signed = increase ? Math.abs(delta.longValue()) : -Math.abs(delta.longValue());
                long result = GuildAdminValues.applyDelta(guild.getExperience(), signed);
                openLevel(viewer, guildId, null, Long.valueOf(result));
            }
        });
    }

    private void requestProfileText(final Player player, final long guildId,
                                    final GuildGuiInput.Purpose purpose, final long version) {
        if (!canBeginEditInput(player, guildId, version, GuildAdminInventoryHolder.Page.PROFILE)) return;
        player.closeInventory();
        input.request(player, purpose, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!admitEdit(viewer, guildId, version, safeFind(guildId) != null,
                        GuildAdminInventoryHolder.Page.PROFILE, null)) return;
                submitProfileText(viewer, guildId, purpose, version, text);
            }
        });
    }

    /** True when the viewer may start an audited edit prompt from an editable page rendered at {@code version}. */
    private boolean canBeginEditInput(Player player, long guildId, long version,
                                      GuildAdminInventoryHolder.Page refreshPage) {
        boolean exists = safeFind(guildId) != null;
        GuildAdminSessionRules.Rejection rejection =
                GuildAdminSessionRules.checkEditSession(canEdit(player), exists, matchesVersion(guildId, version));
        if (rejection == null) return true;
        rejectEditSession(player, guildId, rejection, refreshPage, null);
        return false;
    }

    /**
     * Guard for the chat text that arrives after the prompt closed the inventory: the
     * viewer must still hold {@code guild.admin.edit}, the guild (and for member actions
     * the target) must still exist, and the committed version must still match the page.
     */
    private boolean admitEdit(Player viewer, long guildId, long version, boolean targetExists,
                              GuildAdminInventoryHolder.Page refreshPage, UUID targetId) {
        GuildAdminSessionRules.Rejection rejection =
                GuildAdminSessionRules.checkEditSession(canEdit(viewer), targetExists,
                        matchesVersion(guildId, version));
        if (rejection == null) return true;
        rejectEditSession(viewer, guildId, rejection, refreshPage, targetId);
        return false;
    }

    private void rejectEditSession(Player player, long guildId, GuildAdminSessionRules.Rejection rejection,
                                   GuildAdminInventoryHolder.Page refreshPage, UUID targetId) {
        if (rejection == GuildAdminSessionRules.Rejection.NO_PERMISSION) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (rejection == GuildAdminSessionRules.Rejection.NOT_FOUND) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        say(player, ChatColor.RED, STALE_PAGE);
        if (refreshPage == GuildAdminInventoryHolder.Page.MEMBER && targetId != null) {
            openMember(player, guildId, targetId);
        } else if (refreshPage == GuildAdminInventoryHolder.Page.PROFILE) {
            openProfile(player, guildId);
        } else if (refreshPage == GuildAdminInventoryHolder.Page.LEVEL) {
            openLevel(player, guildId, null, null);
        } else {
            openList(player, "", 0);
        }
    }

    // ----------------------------------------------------------------- actions

    /** Submits one profile field through the matching audited call, bound to the rendered version. */
    private void submitProfileText(final Player player, final long guildId, GuildGuiInput.Purpose purpose,
                                   final long version, final String text) {
        if (gateway == null) {
            say(player, ChatColor.RED, "管理写入后端未接入，无法提交资料修改。");
            return;
        }
        if (safeFind(guildId) == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        final UUID actorId = player.getUniqueId();
        final String actorName = player.getName();
        CompletableFuture<GuildView> pending;
        final String success;
        try {
            switch (purpose) {
                case ADMIN_RENAME:
                    pending = gateway.rename(guildId, text, version, actorId, actorName, "管理面板修改公会名称");
                    success = "公会名称已更新并写入审计。";
                    break;
                case ADMIN_TAG:
                    pending = gateway.setTag(guildId, text, version, actorId, actorName, "管理面板修改公会标签");
                    success = "公会标签已更新并写入审计。";
                    break;
                case ADMIN_TAG_COLOR:
                    pending = gateway.setTagColor(guildId, "clear".equalsIgnoreCase(text) ? "" : text, version,
                            actorId, actorName, "管理面板修改标签颜色");
                    success = "标签颜色已更新并写入审计。";
                    break;
                case ADMIN_MOTD:
                    pending = gateway.setMotd(guildId, text, version, actorId, actorName, "管理面板修改公会公告");
                    success = "公会公告已更新并写入审计。";
                    break;
                default:
                    return;
            }
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            openProfile(player, guildId);
            return;
        }
        pending.whenComplete((view, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
            } else {
                say(player, ChatColor.GREEN, success);
            }
            if (canEdit(player) && noOtherPendingUi(player)) openProfile(player, guildId);
        }));
    }

    private void togglePublic(final Player player, final long guildId, final long version) {
        if (!canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        final GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        if (gateway == null) {
            say(player, ChatColor.RED, "管理写入后端未接入，无法切换公开状态。");
            return;
        }
        if (!matchesVersion(guildId, version)) {
            say(player, ChatColor.RED, STALE_PAGE);
            openProfile(player, guildId);
            return;
        }
        CompletableFuture<GuildView> pending;
        try {
            pending = gateway.setPublic(guildId, !guild.isPublicGuild(), version,
                    player.getUniqueId(), player.getName(), "管理面板切换公开状态");
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            openProfile(player, guildId);
            return;
        }
        pending.whenComplete((view, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
            } else {
                say(player, ChatColor.GREEN, "公开状态已更新并写入审计。");
            }
            GuildAdminInventoryHolder open = ownHolder(player, GuildAdminInventoryHolder.Page.PROFILE);
            if (canEdit(player) && open != null && open.getGuildId() == guildId && !input.has(player.getUniqueId())) {
                openProfile(player, guildId);
            }
        }));
    }

    private void acceptConfirm(final Player player, GuildAdminInventoryHolder holder) {
        final long guildId = holder.getGuildId();
        final GuildAdminInventoryHolder.Confirm confirm = holder.getConfirm();
        if (confirm == GuildAdminInventoryHolder.Confirm.LEVEL && !canEdit(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (confirm == GuildAdminInventoryHolder.Confirm.DELETE && !canDelete(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        if (gateway == null) {
            say(player, ChatColor.RED, "管理写入后端未接入，无法提交该操作。");
            return;
        }
        final long version = holder.getVersion();
        if (!matchesVersion(guildId, version)) {
            say(player, ChatColor.RED, STALE_PAGE);
            if (confirm == GuildAdminInventoryHolder.Confirm.DELETE) {
                openConfirm(player, guildId, confirm, null, null, currentVersion(guildId));
            } else {
                openConfirm(player, guildId, confirm, holder.getPendingLevel(),
                        holder.getPendingExperience(), currentVersion(guildId));
            }
            return;
        }
        final int level = effectiveLevel(guild, holder.getPendingLevel());
        final long experience = effectiveExperience(guild, holder.getPendingExperience());
        player.closeInventory();
        input.request(player, GuildGuiInput.Purpose.ADMIN_REASON, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!confirmAllowed(viewer, guildId, confirm)) return;
                if (!matchesVersion(guildId, version)) {
                    say(viewer, ChatColor.RED, STALE_PAGE);
                    if (confirm == GuildAdminInventoryHolder.Confirm.DELETE) {
                        openConfirm(viewer, guildId, confirm, null, null, currentVersion(guildId));
                    } else {
                        openConfirm(viewer, guildId, confirm, holder.getPendingLevel(),
                                holder.getPendingExperience(), currentVersion(guildId));
                    }
                    return;
                }
                if (confirm == GuildAdminInventoryHolder.Confirm.LEVEL) {
                    submitLevel(viewer, guildId, level, experience, version, text);
                } else {
                    requestDeleteId(viewer, guildId, version, text);
                }
            }
        });
    }

    private void requestDeleteId(final Player player, final long guildId, final long expectedVersion,
                                 final String reason) {
        if (!canDelete(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (safeFind(guildId) == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return;
        }
        if (!matchesVersion(guildId, expectedVersion)) {
            say(player, ChatColor.RED, STALE_PAGE);
            openConfirm(player, guildId, GuildAdminInventoryHolder.Confirm.DELETE, null, null,
                    currentVersion(guildId));
            return;
        }
        say(player, ChatColor.YELLOW, "请再次输入公会 ID " + guildId + " 以确认删除；输入其他内容将取消。");
        input.request(player, GuildGuiInput.Purpose.ADMIN_DELETE_CONFIRM, guildId, new GuildGuiInput.Handler() {
            @Override public void onText(Player viewer, GuildGuiInput.Session session, String text) {
                if (!canDelete(viewer)) {
                    messages.send(viewer, "error.no-permission");
                    return;
                }
                if (safeFind(guildId) == null) {
                    messages.send(viewer, "error.not-found");
                    openList(viewer, "", 0);
                    return;
                }
                if (!matchesVersion(guildId, expectedVersion)) {
                    say(viewer, ChatColor.RED, STALE_PAGE);
                    openConfirm(viewer, guildId, GuildAdminInventoryHolder.Confirm.DELETE, null, null,
                            currentVersion(guildId));
                    return;
                }
                Long typed = GuildAdminValues.parseGuildId(text);
                if (typed == null || typed.longValue() != guildId) {
                    say(viewer, ChatColor.RED, "输入的公会 ID 不匹配，已取消删除。");
                    openDetail(viewer, guildId);
                    return;
                }
                submitDelete(viewer, guildId, expectedVersion, reason);
            }
        });
    }

    private void submitLevel(final Player player, final long guildId, int level, long experience,
                             long expectedVersion, String reason) {
        GuildAdminGateway.Patch patch = GuildAdminGateway.Patch.level(guildId, level, experience, expectedVersion,
                player.getUniqueId(), player.getName(), reason);
        CompletableFuture<GuildAdminGateway.Mutation> pending;
        try {
            pending = gateway.setLevelAndExperience(patch);
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((mutation, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                openDetail(player, guildId);
                return;
            }
            say(player, ChatColor.GREEN, "等级与经验已更新：等级 " + mutation.getLevel() + "，经验 "
                    + mutation.getExperience() + "；已通知 BUFF 观察者。");
            openDetail(player, guildId);
        }));
    }

    private void submitDelete(final Player player, final long guildId, long expectedVersion, String reason) {
        GuildAdminGateway.Patch patch = GuildAdminGateway.Patch.delete(guildId, expectedVersion,
                player.getUniqueId(), player.getName(), reason);
        CompletableFuture<GuildAdminGateway.Mutation> pending;
        try {
            pending = gateway.deleteGuild(patch);
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((mutation, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                openDetail(player, guildId);
                return;
            }
            say(player, ChatColor.GREEN, "公会 " + guildId + " 已删除；取消待发奖励 "
                    + mutation.getCancelledRewards() + " 项。");
            if (mutation.getSnapshotKey() != null) {
                say(player, ChatColor.GRAY, "删除快照: " + mutation.getSnapshotKey());
            }
            openList(player, "", 0);
        }));
    }

    private void cancelConfirm(Player player, GuildAdminInventoryHolder holder) {
        long guildId = holder.getGuildId();
        if (holder.getConfirm() == GuildAdminInventoryHolder.Confirm.IMPORT) {
            openSnapshot(player, holder.getSubject(), 0);
            return;
        }
        if (holder.getConfirm() == GuildAdminInventoryHolder.Confirm.TRANSFER) {
            UUID targetId = holder.getTargetId();
            if (targetId != null && safeFind(guildId) != null) {
                openMember(player, guildId, targetId);
                return;
            }
            openList(player, "", 0);
            return;
        }
        if (holder.getConfirm() == GuildAdminInventoryHolder.Confirm.LEVEL) {
            openLevel(player, guildId, holder.getPendingLevel(), holder.getPendingExperience());
            return;
        }
        if (safeFind(guildId) == null) {
            openList(player, "", 0);
            return;
        }
        openDetail(player, guildId);
    }

    private void requestFlush(final Player player) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        CompletableFuture<Void> pending;
        try {
            pending = operations.flushStorage();
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((ignored, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, "存储刷新失败：" + describe(failure));
                return;
            }
            say(player, ChatColor.GREEN, "存储刷新已提交完成。");
            if (stillShowing(player, GuildAdminInventoryHolder.Page.STATUS)) openStatus(player);
        }));
    }

    private void requestBuffReload(final Player player) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (buffs == null) {
            messages.send(player, "admin.buff-reload-failed", "BUFF 服务未启用");
            return;
        }
        buffs.reloadAsync(new GuildBuffService.ReloadListener() {
            @Override public void onReloadResult(GuildBuffService.ReloadOutcome outcome, String detail) {
                input.runOnPrimaryThread(() -> {
                    if (!player.isOnline()) return;
                    if (!canReconcile(player)) {
                        messages.send(player, "error.no-permission");
                        return;
                    }
                    switch (outcome) {
                        case SUCCESS:
                            messages.send(player, "admin.buff-reload-success");
                            player.sendMessage(buffs.diagnostics());
                            break;
                        case BUSY: messages.send(player, "admin.buff-reload-busy"); break;
                        default:
                            messages.send(player, "admin.buff-reload-failed", detail == null ? "" : detail);
                            break;
                    }
                    if (stillShowing(player, GuildAdminInventoryHolder.Page.STATUS)) openStatus(player);
                });
            }
        });
    }

    private void runIntegrity(final Player player) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        CompletableFuture<IntegrityReport> pending;
        try {
            pending = operations.inspectDatabase();
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((report, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, "完整性检查失败：" + describe(failure));
                return;
            }
            lastReport = report;
            lastReportAt = System.currentTimeMillis();
            say(player, report.isHealthy() ? ChatColor.GREEN : ChatColor.RED,
                    "完整性检查完成：" + (report.isHealthy()
                            ? "未发现结构性问题" : report.getViolations().size() + " 项问题")
                            + "（只读，未做修复）");
            openIntegrity(player, 0);
        }));
    }

    private void runStorageStatus(final Player player) {
        if (!canReconcile(player)) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (gateway == null) {
            say(player, ChatColor.RED, "存储状态后端未接入。");
            return;
        }
        CompletableFuture<GuildAdminGateway.StorageSummary> pending;
        try {
            pending = gateway.storageStatus();
        } catch (RuntimeException failure) {
            say(player, ChatColor.RED, describe(failure));
            return;
        }
        pending.whenComplete((summary, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                return;
            }
            lastStorage = summary;
            if (stillShowing(player, GuildAdminInventoryHolder.Page.STATUS)) openStatus(player);
        }));
    }

    // ----------------------------------------------------------------- helpers

    /** Runs one typed write and reports its outcome on the primary thread. */
    private void run(Player player, CompletableFuture<?> pending, final String success, final Runnable after) {
        if (pending == null) {
            messages.send(player, "error.storage");
            return;
        }
        pending.whenComplete((ignored, failure) -> input.runOnPrimaryThread(() -> {
            if (!player.isOnline()) return;
            if (failure != null) {
                say(player, ChatColor.RED, describe(failure));
                return;
            }
            if (success != null) say(player, ChatColor.GREEN, success);
            if (after != null) after.run();
        }));
    }

    private Inventory create(GuildAdminInventoryHolder holder, int size, String title) {
        Inventory inventory = Bukkit.createInventory(holder, size, GuildGuiIcons.color(title));
        holder.setInventory(inventory);
        return inventory;
    }

    private void show(Player player, Inventory inventory) {
        player.openInventory(inventory);
    }

    private void navigation(Inventory inventory, int page, int pages, int total) {
        if (page > 0) {
            inventory.setItem(SLOT_PREV, GuildGuiIcons.button(Material.ARROW, "&e上一页", "&7第 " + page + " 页"));
        } else {
            inventory.setItem(SLOT_PREV, GuildGuiIcons.filler());
        }
        inventory.setItem(SLOT_PAGE, GuildGuiIcons.button(Material.PAPER, "&7第 &f" + (page + 1) + " &7/ &f"
                + Math.max(1, pages) + " &7页", "&7共 &f" + total + " &7项"));
        if (page + 1 < pages) {
            inventory.setItem(SLOT_NEXT, GuildGuiIcons.button(Material.ARROW, "&e下一页",
                    "&7第 " + (page +2) + " 页"));
        } else {
            inventory.setItem(SLOT_NEXT, GuildGuiIcons.filler());
        }
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&c关闭"));
    }

    /** The open top inventory when it is this viewer's admin holder for {@code page}; otherwise null. */
    private GuildAdminInventoryHolder ownHolder(Player player, GuildAdminInventoryHolder.Page page) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuildAdminInventoryHolder)) {
            return null;
        }
        GuildAdminInventoryHolder open =
                (GuildAdminInventoryHolder) player.getOpenInventory().getTopInventory().getHolder();
        if (open.getPage() != page || !open.getViewerId().equals(player.getUniqueId())) return null;
        return open;
    }

    private boolean stillShowing(Player player, GuildAdminInventoryHolder.Page page) {
        return ownHolder(player, page) != null;
    }

    /** The viewer has no other administrator prompt or panel waiting that a late reply must not replace. */
    private boolean noOtherPendingUi(Player player) {
        if (input.has(player.getUniqueId())) return false;
        return player.getOpenInventory().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING;
    }

    /** Current committed {@code updated_at} of one guild, or 0 when it cannot be read. */
    private long currentVersion(long guildId) {
        return GuildAdminSessionRules.renderedVersion(timestamps(guildId));
    }

    /** True only when the guild still exists at exactly the version the page was rendered with. */
    private boolean matchesVersion(long guildId, long expectedVersion) {
        return GuildAdminSessionRules.matchesVersion(timestamps(guildId), expectedVersion);
    }

    private boolean confirmAllowed(Player player, long guildId, GuildAdminInventoryHolder.Confirm confirm) {
        boolean permitted = confirm == GuildAdminInventoryHolder.Confirm.DELETE ? canDelete(player) : canEdit(player);
        if (!permitted) {
            messages.send(player, "error.no-permission");
            return false;
        }
        if (safeFind(guildId) == null) {
            messages.send(player, "error.not-found");
            openList(player, "", 0);
            return false;
        }
        return true;
    }

    private boolean canView(Player player) {
        return has(player, PERMISSION_VIEW);
    }

    private boolean canEdit(Player player) {
        return has(player, PERMISSION_EDIT);
    }

    private boolean canDelete(Player player) {
        return has(player, PERMISSION_DELETE);
    }

    private boolean canReconcile(Player player) {
        return has(player, PERMISSION_RECONCILE);
    }

    private boolean canStorage(Player player) {
        return has(player, PERMISSION_STORAGE);
    }

    private boolean has(Player player, String node) {
        return player.hasPermission(PERMISSION_ADMIN) || player.hasPermission(node);
    }

    private List<GuildView> safeList() {
        try {
            return service.listGuilds();
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    private GuildView safeFind(long guildId) {
        try {
            return service.findById(guildId).orElse(null);
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    private GuildAdminGateway.Timestamps timestamps(long guildId) {
        if (gateway == null) return null;
        try {
            return gateway.timestamps(guildId);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private int memberLimit(GuildView guild) {
        try {
            return service.memberLimit(guild);
        } catch (GuildServiceException unavailable) {
            return 0;
        }
    }

    private long requiredExperience(int level) {
        if (upgradeRules == null) return 0L;
        try {
            return upgradeRules.requiredExperienceForNextLevel(Math.max(Guild.MIN_LEVEL, level));
        } catch (RuntimeException invalid) {
            return 0L;
        }
    }

    private int maxLevel() {
        return upgradeRules == null ? 100 : upgradeRules.getMaxLevel();
    }

    private List<String> permissionLines(long guildId) {
        List<String> lore = new ArrayList<String>();
        for (GuildPermissionKey key : GuildPermissionKey.values()) {
            String minimum;
            try {
                GuildRole role = service.getPermissionMinimumRole(guildId, key);
                minimum = role == null ? "未设置" : role.name();
            } catch (GuildServiceException unavailable) {
                minimum = "读取失败";
            }
            lore.add("&7" + key.name() + ": &f" + minimum);
        }
        return lore;
    }

    private int onlineCount(GuildView guild) {
        int count = 0;
        for (GuildView.MemberView member : guild.getMembers()) {
            if (isOnline(member.getPlayerId())) count++;
        }
        return count;
    }

    private static boolean isOnline(UUID playerId) {
        Player online = playerId == null ? null : Bukkit.getPlayer(playerId);
        return online != null && online.isOnline();
    }

    private static List<GuildView.MemberView> sortedMembers(GuildView guild) {
        List<GuildView.MemberView> members = new ArrayList<GuildView.MemberView>(guild.getMembers());
        members.sort((first, second) -> {
            int byRole = Integer.compare(second.getRoleLevel(), first.getRoleLevel());
            if (byRole != 0) return byRole;
            return first.getPlayerId().toString().compareTo(second.getPlayerId().toString());
        });
        return members;
    }

    private static GuildRole parseRole(String role) {
        if (role == null) return GuildRole.MEMBER;
        try {
            return GuildRole.valueOf(role);
        } catch (IllegalArgumentException unknown) {
            return GuildRole.MEMBER;
        }
    }

    private static GuildRole promote(GuildRole current) {
        if (current == GuildRole.MEMBER) return GuildRole.ADMIN;
        if (current == GuildRole.ADMIN) return GuildRole.DEPUTY;
        return null;
    }

    private static GuildRole demote(GuildRole current) {
        if (current == GuildRole.DEPUTY) return GuildRole.ADMIN;
        if (current == GuildRole.ADMIN) return GuildRole.MEMBER;
        return null;
    }

    private static int effectiveLevel(GuildView guild, Integer pendingLevel) {
        return pendingLevel == null ? guild.getLevel() : pendingLevel.intValue();
    }

    private static long effectiveExperience(GuildView guild, Long pendingExperience) {
        return pendingExperience == null ? guild.getExperience() : pendingExperience.longValue();
    }

    private static String displayName(UUID playerId) {
        if (playerId == null) return "";
        Player online = Bukkit.getPlayer(playerId);
        if (online != null) return online.getName();
        OfflinePlayer offline = Bukkit.getOfflinePlayer(playerId);
        String name = offline == null ? null : offline.getName();
        if (name != null && !name.isEmpty()) return name;
        String raw = playerId.toString();
        return raw.length() > 8 ? raw.substring(0, 8) : raw;
    }

    private static String describe(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null
                && (cause instanceof CompletionException || cause instanceof ExecutionException)) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isEmpty() ? cause.getClass().getSimpleName() : message;
    }

    private void say(Player player, ChatColor color, String text) {
        player.sendMessage(messages.get("prefix") + color + text);
    }

    private static String formatStamp(GuildAdminGateway.Timestamps stamps, boolean created) {
        if (stamps == null) return "未知";
        long value = created ? stamps.getCreatedAt() : stamps.getUpdatedAt();
        return formatInstant(value);
    }

    private static String formatInstant(Instant instant) {
        return instant == null ? "未知" : STAMP_FORMAT.format(instant);
    }

    private static String formatInstant(long epochMillis) {
        return epochMillis <= 0L ? "未知" : STAMP_FORMAT.format(Instant.ofEpochMilli(epochMillis));
    }

    private static String stateColor(String state) {
        if (state == null) return "&7";
        if ("PENDING".equals(state)) return "&e";
        if ("FAILED".equals(state)) return "&c";
        if ("SUCCEEDED".equals(state)) return "&a";
        return "&6";
    }

    private static String emptyTo(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : ChatColor.translateAlternateColorCodes('&', value);
    }

    private static String stripMotd(String motd) {
        return motd == null ? "" : LegacyColorCodec.strip(ChatColor.translateAlternateColorCodes('&', motd));
    }

    private static List<String> lines(String... values) {
        List<String> list = new ArrayList<String>();
        if (values != null) {
            for (String value : values) list.add(value == null ? "" : value);
        }
        return list;
    }

    private static String[] toLore(List<String> values) {
        return values.toArray(new String[values.size()]);
    }

    private static List<String> wrap(String text) {
        List<String> lines = new ArrayList<String>();
        if (text == null || text.isEmpty()) {
            lines.add("&7无");
            return lines;
        }
        String remaining = ChatColor.translateAlternateColorCodes('&', text);
        int guard = 0;
        while (!remaining.isEmpty() && guard++ < 8) {
            if (remaining.length() <= 32) {
                lines.add("&7" + remaining);
                break;
            }
            lines.add("&7" + remaining.substring(0, 32));
            remaining = remaining.substring(32);
        }
        return lines;
    }
}
