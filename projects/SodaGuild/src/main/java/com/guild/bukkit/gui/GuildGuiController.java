package com.guild.bukkit.gui;

import com.guild.bukkit.GuildAuthorizer;
import com.guild.bukkit.GuildChatRouter;
import com.guild.bukkit.GuildChatState;
import com.guild.bukkit.GuildFeatures;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import com.guild.bukkit.service.RequestRegistry;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.core.LegacyColorCodec;
import com.guild.core.MemberTitle;
import com.guild.persistence.PlayerSettings;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Player inventory panel for SodaGuild.
 *
 * <p>Every page is driven exclusively by a typed {@link GuildInventoryHolder}; no
 * click is ever resolved from an inventory title or item name, and no click
 * dispatches a command string. Each action re-validates the viewer's session,
 * guild membership, target and guild-internal role before it calls the same
 * typed service and {@link AsyncGuildOperations} writer as the text commands, so
 * the panel and the commands share one authorization and one write path.</p>
 *
 * <p>This class also owns the plugin's single {@link AsyncPlayerChatEvent}
 * consumer, delegated to {@link GuildGuiInput}, so the player panel and the admin
 * panel can never consume one chat message twice.</p>
 */
public final class GuildGuiController implements Listener {
    private static final int LIST_ROWS = 6;
    private static final int LIST_SIZE = LIST_ROWS * 9;
    private static final int LIST_SLOTS = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_BACK = 48;
    private static final int SLOT_PAGE = 49;
    private static final int SLOT_CLOSE = 50;
    private static final int SLOT_SEARCH = 46;
    private static final int SLOT_NEXT = 53;
    private static final int SMALL_SIZE = 27;
    private static final int SLOT_SMALL_BACK = 26;

    private static final GuildRole[] ROLE_CYCLE = {
            GuildRole.MEMBER, GuildRole.ADMIN, GuildRole.DEPUTY, GuildRole.OWNER
    };

    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final GuildAuthorizer authorizer;
    private final MessageService messages;
    private final GuildFeatures features;
    private final EconomyGateway economy;
    private final GuildUpgradeRules upgradeRules;
    private final GuildChatState chatState;
    private final GuildChatRouter chatRouter;
    private final GuildGuiInput input;
    private final GuildActivityPanel activity;
    private final GuildPlayerRequests requests;

    public GuildGuiController(BukkitGuildService service, AsyncGuildOperations operations, GuildAuthorizer authorizer,
                              MessageService messages, GuildFeatures features, EconomyGateway economy,
                              GuildUpgradeRules upgradeRules, GuildChatState chatState, GuildChatRouter chatRouter,
                              GuildGuiInput input, GuildActivityPanel activity) {
        if (input == null) {
            throw new NullPointerException("input");
        }
        this.service = service;
        this.operations = operations;
        this.authorizer = authorizer;
        this.messages = messages;
        this.features = features;
        this.economy = economy;
        this.upgradeRules = upgradeRules;
        this.chatState = chatState;
        this.chatRouter = chatRouter;
        this.input = input;
        this.activity = activity;
        this.requests = new GuildPlayerRequests(service, operations, authorizer, messages);
    }

    /** The shared guarded input store; the admin panel reuses this instance. */
    public GuildGuiInput getInput() { return input; }

    // ------------------------------------------------------------------ entry

    /** `/sodaguild gui` and `/guildgui`: own-guild menu, or the no-guild root. */
    public void openMain(Player player) {
        if (!guardEnabled(player)) return;
        GuildView guild = ownGuild(player);
        if (guild == null) {
            openRoot(player);
            return;
        }
        openMain(player, guild);
    }

    private void openMain(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.MAIN);
        Inventory inventory = create(holder, LIST_SIZE, "&6公会面板 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        inventory.setItem(4, GuildGuiIcons.button(Material.BOOK, "&e" + guild.getName(),
                "&7ID: &f" + guild.getId(),
                "&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience(),
                "&7成员: &f" + guild.getMemberCount() + " &7上限: &f" + safeMemberLimit(guild),
                features.isTagEnabled() ? "&7标签: &r" + guild.getTagLegacy() : "&7标签: &8已关闭",
                "&7公开: &f" + (guild.isPublicGuild() ? "是" : "否")));

        inventory.setItem(19, GuildGuiIcons.button(Material.SKULL_ITEM, 1, "&b成员管理", "&7查看成员并执行治理操作"));
        inventory.setItem(20, GuildGuiIcons.button(Material.EYE_OF_ENDER, "&a在线成员", "&7当前在线: " + onlineCount(guild)));
        inventory.setItem(21, GuildGuiIcons.button(Material.PAPER, "&e今日贡献排行", "&7查看本会今日贡献前十"));
        inventory.setItem(22, GuildGuiIcons.button(Material.NAME_TAG, "&d称号与昵称", "&7为自己或下属成员设置"));
        if (authorizer.can(player, guild.getId(), GuildPermissionKey.INVITE)) {
            inventory.setItem(23, GuildGuiIcons.button(Material.EMERALD, "&a邀请玩家", "&7输入玩家名发出邀请"));
            inventory.setItem(24, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&e入会申请",
                    "&7待处理: " + pendingRequestCount(guild), "&7查看并批准或拒绝"));
        } else {
            inventory.setItem(23, GuildGuiIcons.unavailable("&8邀请玩家", "&7需要邀请权限"));
            inventory.setItem(24, GuildGuiIcons.unavailable("&8入会申请", "&7需要邀请权限"));
        }
        if (authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN)) {
            inventory.setItem(25, GuildGuiIcons.button(Material.REDSTONE_COMPARATOR, "&c公会设置", "&7名称 / 标签 / 公告 / 公开状态"));
            inventory.setItem(26, GuildGuiIcons.button(Material.ENCHANTED_BOOK, "&c角色权限", "&7设置每项权限的最低角色"));
        } else {
            inventory.setItem(25, GuildGuiIcons.unavailable("&8公会设置", "&7需要公会管理权限"));
            inventory.setItem(26, GuildGuiIcons.unavailable("&8角色权限", "&7需要公会管理权限"));
        }
        inventory.setItem(28, GuildGuiIcons.button(Material.GOLD_INGOT, "&6公会银行",
                "&7余额: &f" + guild.getBankBalance(),
                features.isBankEnabled() ? "&7存入 / 取出" : "&8银行功能已关闭"));
        inventory.setItem(29, GuildGuiIcons.button(Material.EXP_BOTTLE, "&a公会升级",
                "&7当前等级: &f" + guild.getLevel(),
                "&7查看升级条件并确认"));
        inventory.setItem(30, GuildGuiIcons.button(Material.WATCH, "&b公会在线奖励", "&7今日档位 / 下一档 / 发放状态"));
        inventory.setItem(31, GuildGuiIcons.button(Material.SIGN, "&e公会聊天",
                "&7公会: " + onOff(chatState.isGuildChat(player.getUniqueId())),
                "&7管理: " + onOff(chatState.isOfficerChat(player.getUniqueId()))));
        inventory.setItem(32, GuildGuiIcons.button(Material.REDSTONE_TORCH_ON, "&d个人设置", "&7邀请与上下线通知"));
        inventory.setItem(33, GuildGuiIcons.button(Material.PAPER, "&f公会详情", "&7完整信息与公告"));
        inventory.setItem(34, GuildGuiIcons.button(Material.MAP, "&b浏览/查找公会", "&7查看公开公会或按名称查找私会"));

        if (guild.getOwnerId().equals(player.getUniqueId())) {
            inventory.setItem(47, GuildGuiIcons.button(Material.TNT, "&c解散公会", "&7需要二次确认"));
        } else {
            inventory.setItem(47, GuildGuiIcons.button(Material.WOOD_DOOR, "&e退出公会", "&7需要二次确认"));
        }
        inventory.setItem(45, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&f帮助", "&7命令与面板对照"));
        inventory.setItem(53, GuildGuiIcons.button(Material.BARRIER, "&7关闭"));
        player.openInventory(inventory);
    }

    /** Guild-independent root: create, browse, pending invitation and request. */
    public void openRoot(Player player) {
        if (!guardEnabled(player)) return;
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), 0L,
                GuildInventoryHolder.Action.ROOT);
        Inventory inventory = create(holder, LIST_SIZE, "&6公会面板");
        decorate(inventory, 0, LIST_SLOTS);

        inventory.setItem(4, GuildGuiIcons.button(Material.BOOK, "&e你还没有加入公会",
                "&7创建自己的公会，或浏览现有公会申请加入。"));

        if (player.hasPermission("guild.create") || player.hasPermission("guild.admin")) {
            inventory.setItem(19, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a创建公会", "&7输入公会名称"));
        } else {
            inventory.setItem(19, GuildGuiIcons.unavailable("&8创建公会", "&7需要 guild.create 权限"));
        }
        inventory.setItem(20, GuildGuiIcons.button(Material.MAP, "&b浏览公会", "&7分页查看公开公会"));
        inventory.setItem(21, GuildGuiIcons.button(Material.COMPASS, "&e查找公会", "&7按精确名称查找公开或私有公会"));

        RequestRegistry.PendingEntry invitation = safeInvitation(player);
        if (invitation != null) {
            GuildView invited = safeFind(invitation.getGuildId());
            inventory.setItem(22, GuildGuiIcons.button(Material.PAPER, "&d待处理邀请",
                    "&7公会: &f" + (invited == null ? "#" + invitation.getGuildId() : invited.getName()),
                    "&7点击查看并接受或拒绝"));
        }
        RequestRegistry.PendingEntry request = safeRequest(player);
        if (request != null) {
            GuildView target = safeFind(request.getGuildId());
            inventory.setItem(23, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&e已提交入会申请",
                    "&7公会: &f" + (target == null ? "#" + request.getGuildId() : target.getName()),
                    "&7点击取消申请"));
        }
        inventory.setItem(31, GuildGuiIcons.button(Material.REDSTONE_TORCH_ON, "&d个人设置", "&7邀请与上下线通知"));
        inventory.setItem(45, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&f帮助", "&7命令与面板对照"));
        inventory.setItem(53, GuildGuiIcons.button(Material.BARRIER, "&7关闭"));
        player.openInventory(inventory);
    }

    /** `/sodaguild bank` and `/guildgui bank`. */
    public void openBank(Player player) {
        if (!guardEnabled(player)) return;
        GuildView guild = ownGuild(player);
        if (guild == null) {
            messages.send(player, "error.no-guild");
            return;
        }
        if (!features.isBankEnabled()) {
            messages.send(player, "error.feature-disabled");
            return;
        }
        openBank(player, guild);
    }

    private void openBank(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.BANK);
        Inventory inventory = create(holder, SMALL_SIZE, "&6公会银行");
        decorate(inventory, 0, SMALL_SIZE);

        inventory.setItem(4, GuildGuiIcons.button(Material.GOLD_INGOT, "&6余额: &f" + guild.getBankBalance(),
                "&7货币: &f" + safeCurrencyName()));
        inventory.setItem(11, GuildGuiIcons.button(Material.EMERALD, "&a存入", "&7输入金额后从你的余额扣除并存入公会银行"));
        if (authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN)) {
            inventory.setItem(15, GuildGuiIcons.button(Material.REDSTONE, "&c取出", "&7输入金额后取出到你的余额",
                    "&7需要二次确认"));
        } else {
            inventory.setItem(15, GuildGuiIcons.unavailable("&8取出", "&7需要公会管理权限"));
        }
        if (!economyAvailable()) {
            inventory.setItem(13, GuildGuiIcons.unavailable("&8经济系统不可用", "&7服务器尚未配置 Vault 经济"));
        }
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    /** `/guildgui activity`: the guild online-reward page. */
    public void openActivity(Player player) {
        if (!guardEnabled(player)) return;
        GuildView guild = ownGuild(player);
        if (guild == null) {
            messages.send(player, "error.no-guild");
            return;
        }
        openActivity(player, guild);
    }

    private void openActivity(Player player, GuildView guild) {
        final long guildId = guild.getId();
        final UUID viewerId = player.getUniqueId();
        GuildActivityPanel.Snapshot snapshot = activity == null
                ? GuildActivityPanel.Snapshot.unavailable("在线奖励模块未启用或未加载")
                : safeSnapshot(guildId, viewerId);
        renderActivity(player, guildId, snapshot);

        // Detailed reward lines live in the activity ledger, so they are loaded
        // asynchronously and applied only while this exact page is still open.
        if (activity != null) {
            activity.load(guildId, viewerId, loaded -> input.runOnPrimaryThread(() -> {
                if (loaded == null || !player.isOnline()) return;
                if (!isShowingActivity(player, guildId)) return;
                renderActivity(player, guildId, loaded);
            }));
        }
    }

    private GuildActivityPanel.Snapshot safeSnapshot(long guildId, UUID viewerId) {
        try {
            GuildActivityPanel.Snapshot snapshot = activity.snapshot(guildId, viewerId);
            return snapshot == null ? GuildActivityPanel.Snapshot.unavailable("在线奖励模块未返回数据") : snapshot;
        } catch (RuntimeException unavailable) {
            return GuildActivityPanel.Snapshot.unavailable("在线奖励数据暂时不可用");
        }
    }

    /** True only while this viewer still has the activity page of this guild open. */
    private boolean isShowingActivity(Player player, long guildId) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuildInventoryHolder)) return false;
        GuildInventoryHolder open = (GuildInventoryHolder) player.getOpenInventory().getTopInventory().getHolder();
        return open.getAction() == GuildInventoryHolder.Action.ACTIVITY
                && open.getGuildId() == guildId
                && open.getViewerId().equals(player.getUniqueId());
    }

    private void renderActivity(Player player, long guildId, GuildActivityPanel.Snapshot snapshot) {
        if (snapshot == null) {
            snapshot = GuildActivityPanel.Snapshot.unavailable("在线奖励模块未返回数据");
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guildId,
                GuildInventoryHolder.Action.ACTIVITY);
        Inventory inventory = create(holder, LIST_SIZE, "&6公会在线奖励");
        decorate(inventory, 0, LIST_SLOTS);

        if (!snapshot.isEnabled()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8在线奖励未启用",
                    "&7原因: &f" + (snapshot.getReason() == null ? "未配置" : snapshot.getReason())));
        } else {
            inventory.setItem(10, GuildGuiIcons.button(Material.WATCH, "&b今日已结算档位",
                    "&7已结算: &f" + snapshot.getSettledTiersToday() + " &7/ &f" + snapshot.getDailyTiers(),
                    "&7今日在线: &f" + formatDuration(snapshot.getOnlineSecondsToday())));
            long next = snapshot.getSecondsToNextTier();
            inventory.setItem(11, GuildGuiIcons.button(Material.WATCH, "&e下一档",
                    next < 0L ? "&7今日档位已全部结算" : "&7还需在线: &f" + formatDuration(next),
                    "&7档位间隔: &f" + snapshot.getTierMinutes() + " 分钟",
                    "&7时区: &f" + snapshot.getTimezone()));
            List<String> granted = loreOrNone(snapshot.getGranted(), "&7今日暂无已发放奖励");
            inventory.setItem(13, GuildGuiIcons.button(Material.CHEST, "&a已发放奖励",
                    granted.toArray(new String[granted.size()])));
            List<String> pending = loreOrNone(snapshot.getPending(), "&7没有等待发放的奖励");
            inventory.setItem(15, GuildGuiIcons.button(Material.HOPPER, "&e待发放奖励",
                    pending.toArray(new String[pending.size()])));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        inventory.setItem(SLOT_PAGE, GuildGuiIcons.button(Material.PAPER, "&7说明",
                "&7公会经验只增不减，不扣余额。"));
        player.openInventory(inventory);
    }

    // -------------------------------------------------------------- list pages

    private void openBrowse(Player player, int page) {
        List<GuildView> all = new ArrayList<GuildView>(service.listGuilds());
        List<GuildView> visible = new ArrayList<GuildView>();
        for (GuildView guild : all) {
            if (guild.isPublicGuild()) {
                visible.add(guild);
            }
        }
        Collections.sort(visible, new Comparator<GuildView>() {
            @Override public int compare(GuildView first, GuildView second) {
                int byMembers = Integer.compare(second.getMemberCount(), first.getMemberCount());
                return byMembers != 0 ? byMembers : Long.compare(first.getId(), second.getId());
            }
        });
        int pages = pageCount(visible.size());
        int current = clampPage(page, pages);
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), 0L,
                GuildInventoryHolder.Action.BROWSE, current);
        Inventory inventory = create(holder, LIST_SIZE, "&6浏览公会");
        decorate(inventory, 0, LIST_SLOTS);

        int from = current * LIST_SLOTS;
        for (int index = 0; index < LIST_SLOTS; index++) {
            int position = from + index;
            if (position >= visible.size()) break;
            GuildView guild = visible.get(position);
            holder.setGuild(index, guild.getId());
            inventory.setItem(index, GuildGuiIcons.button(Material.BANNER, 1, "&e" + guild.getName(),
                    "&7ID: &f" + guild.getId(),
                    "&7等级: &f" + guild.getLevel() + " &7成员: &f" + guild.getMemberCount(),
                    features.isTagEnabled() ? "&7标签: &r" + guild.getTagLegacy() : "&7标签: &8已关闭",
                    "&a点击查看详情"));
        }
        if (visible.isEmpty()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8没有可浏览的公开公会",
                    "&7服主可以开启公会公开状态。"));
        }
        navigation(inventory, holder, current, pages, visible.size());
        inventory.setItem(SLOT_SEARCH, GuildGuiIcons.button(Material.COMPASS, "&e查找公会",
                "&7输入精确名称，可查找公开或私有公会"));
        player.openInventory(inventory);
    }

    private void openInvitation(Player player) {
        RequestRegistry.PendingEntry invitation = safeInvitation(player);
        if (invitation == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildView guild = safeFind(invitation.getGuildId());
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), invitation.getGuildId(),
                GuildInventoryHolder.Action.INVITATION);
        Inventory inventory = create(holder, SMALL_SIZE, "&6公会邀请");
        decorate(inventory, 0, SMALL_SIZE);
        inventory.setItem(4, GuildGuiIcons.button(Material.PAPER, "&d公会邀请",
                "&7公会: &f" + (guild == null ? "#" + invitation.getGuildId() : guild.getName()),
                guild == null ? "&8目标公会已不存在" : "&7会长: &f" + displayName(guild.getOwnerId())));
        inventory.setItem(11, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a接受邀请", "&7加入该公会"));
        inventory.setItem(15, GuildGuiIcons.button(Material.REDSTONE_BLOCK, "&c拒绝邀请", "&7删除待处理邀请"));
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openDetail(Player player, long guildId, int returnPage) {
        GuildView guild = safeFind(guildId);
        if (guild == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guildId,
                GuildInventoryHolder.Action.DETAIL, returnPage);
        Inventory inventory = create(holder, LIST_SIZE, "&6公会详情 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        List<String> lore = new ArrayList<String>();
        lore.add("&7ID: &f" + guild.getId());
        lore.add("&7等级: &f" + guild.getLevel() + " &7经验: &f" + guild.getExperience());
        lore.add("&7成员: &f" + guild.getMemberCount() + " &7上限: &f" + safeMemberLimit(guild));
        lore.add("&7会长: &f" + displayName(guild.getOwnerId()));
        lore.add("&7公开: &f" + (guild.isPublicGuild() ? "是" : "否"));
        if (features.isTagEnabled()) lore.add("&7标签: &r" + guild.getTagLegacy());
        inventory.setItem(4, GuildGuiIcons.button(Material.BOOK, "&e" + guild.getName(),
                lore.toArray(new String[lore.size()])));

        if (features.isMotdEnabled()) {
            List<String> motd = wrap(guild.getMotd());
            inventory.setItem(13, GuildGuiIcons.button(Material.PAPER, "&b公会公告",
                    motd.toArray(new String[motd.size()])));
        }

        List<String> memberLore = new ArrayList<String>();
        memberLore.add("&7成员列表 (最多显示 10 人):");
        int shown = 0;
        for (GuildView.MemberView member : sortedMembers(guild)) {
            if (shown++ >= 10) break;
            memberLore.add("&7- &f" + displayName(member.getPlayerId()) + " &8" + member.getRole());
        }
        inventory.setItem(22, GuildGuiIcons.button(Material.SKULL_ITEM, 1, "&b成员",
                memberLore.toArray(new String[memberLore.size()])));

        GuildView own = ownGuild(player);
        if (own != null && own.getId() == guild.getId()) {
            inventory.setItem(31, GuildGuiIcons.button(Material.ARROW, "&e返回公会面板", "&7回到本会菜单"));
        } else if (own == null) {
            if (guild.isPublicGuild()) {
                inventory.setItem(31, GuildGuiIcons.button(Material.EMERALD, "&a加入公会", "&7立即加入"));
            } else {
                inventory.setItem(31, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&e申请加入", "&7提交入会申请等待审批"));
            }
        } else {
            inventory.setItem(31, GuildGuiIcons.unavailable("&8无法加入", "&7你已经在其他公会中"));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回浏览列表"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&7关闭"));
        player.openInventory(inventory);
    }

    private void openMembers(Player player, GuildView guild, int page) {
        List<GuildView.MemberView> members = sortedMembers(guild);
        int pages = pageCount(members.size());
        int current = clampPage(page, pages);
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.MEMBERS, current);
        Inventory inventory = create(holder, LIST_SIZE, "&6成员管理 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        int from = current * LIST_SLOTS;
        for (int index = 0; index < LIST_SLOTS; index++) {
            int position = from + index;
            if (position >= members.size()) break;
            GuildView.MemberView member = members.get(position);
            holder.setMember(index, member.getPlayerId());
            Player online = Bukkit.getPlayer(member.getPlayerId());
            boolean isOnline = online != null && online.isOnline();
            List<String> lore = new ArrayList<String>();
            lore.add("&7职位: &f" + member.getRole());
            lore.add("&7称号: &r" + member.getTitle());
            lore.add("&7贡献: &f" + member.getContribution() + " &7今日: &f" + member.getDailyContribution());
            lore.add("&7状态: " + (isOnline ? "&a在线" : "&8离线"));
            if (member.isMuted()) lore.add("&c已禁言");
            if (!isOnline) lore.add("&8UUID: " + member.getPlayerId());
            lore.add("&a点击管理该成员");
            inventory.setItem(index, GuildGuiIcons.button(Material.SKULL_ITEM, 1,
                    "&f" + memberName(member), lore.toArray(new String[lore.size()])));
        }
        if (members.isEmpty()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8没有成员"));
        }
        navigation(inventory, holder, current, pages, members.size());
        player.openInventory(inventory);
    }

    private void openOnline(Player player, GuildView guild) {
        List<GuildView.MemberView> online = new ArrayList<GuildView.MemberView>();
        for (GuildView.MemberView member : sortedMembers(guild)) {
            Player candidate = Bukkit.getPlayer(member.getPlayerId());
            if (candidate != null && candidate.isOnline()) {
                online.add(member);
            }
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.ONLINE);
        Inventory inventory = create(holder, LIST_SIZE, "&6在线成员 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        int index = 0;
        for (GuildView.MemberView member : online) {
            if (index >= LIST_SLOTS) break;
            holder.setMember(index, member.getPlayerId());
            inventory.setItem(index++, GuildGuiIcons.button(Material.EYE_OF_ENDER, "&a" + memberName(member),
                    "&7职位: &f" + member.getRole(),
                    "&7称号: &r" + member.getTitle(),
                    "&7今日贡献: &f" + member.getDailyContribution()));
        }
        if (online.isEmpty()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8当前没有在线成员"));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        inventory.setItem(SLOT_PAGE, GuildGuiIcons.button(Material.PAPER, "&7在线 " + online.size()
                + " / " + guild.getMemberCount()));
        player.openInventory(inventory);
    }

    private void openTop(Player player, GuildView guild) {
        List<GuildView.MemberView> ranked = new ArrayList<GuildView.MemberView>(guild.getMembers());
        Collections.sort(ranked, new Comparator<GuildView.MemberView>() {
            @Override public int compare(GuildView.MemberView first, GuildView.MemberView second) {
                int byContribution = Long.compare(second.getDailyContribution(), first.getDailyContribution());
                return byContribution != 0 ? byContribution
                        : first.getPlayerId().toString().compareTo(second.getPlayerId().toString());
            }
        });
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.TOP);
        Inventory inventory = create(holder, LIST_SIZE, "&6今日贡献排行 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        int limit = Math.min(LIST_SLOTS, ranked.size());
        for (int index = 0; index < limit; index++) {
            GuildView.MemberView member = ranked.get(index);
            holder.setMember(index, member.getPlayerId());
            inventory.setItem(index, GuildGuiIcons.button(Material.PAPER, "&e#" + (index + 1) + " &f" + memberName(member),
                    "&7今日贡献: &f" + member.getDailyContribution(),
                    "&7总贡献: &f" + member.getContribution()));
        }
        if (ranked.isEmpty()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8没有排行数据"));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openRequests(Player player, GuildView guild, int page) {
        List<RequestRegistry.PendingEntry> pending = service.joinRequests(guild.getId());
        int pages = pageCount(pending.size());
        int current = clampPage(page, pages);
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.REQUESTS, current);
        Inventory inventory = create(holder, LIST_SIZE, "&6入会申请 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        int from = current * LIST_SLOTS;
        for (int index = 0; index < LIST_SLOTS; index++) {
            int position = from + index;
            if (position >= pending.size()) break;
            RequestRegistry.PendingEntry entry = pending.get(position);
            holder.setMember(index, entry.getPlayerId());
            inventory.setItem(index, GuildGuiIcons.button(Material.SKULL_ITEM, 1,
                    "&f" + displayName(entry.getPlayerId()),
                    "&8UUID: " + entry.getPlayerId(),
                    "&7提交时间: &f" + formatInstant(entry.getCreatedAt()),
                    "&a点击批准或拒绝"));
        }
        if (pending.isEmpty()) {
            inventory.setItem(22, GuildGuiIcons.unavailable("&8没有待处理申请"));
        }
        navigation(inventory, holder, current, pages, pending.size());
        player.openInventory(inventory);
    }

    private void openRequestActions(Player player, GuildView guild, UUID targetId) {
        if (targetId == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.REQUEST_ACTIONS, 0, targetId,
                GuildInventoryHolder.Confirm.NONE, 0L, null);
        Inventory inventory = create(holder, SMALL_SIZE, "&6处理入会申请");
        decorate(inventory, 0, SMALL_SIZE);

        inventory.setItem(4, GuildGuiIcons.button(Material.SKULL_ITEM, 1, "&f" + displayName(targetId),
                "&8UUID: " + targetId));
        inventory.setItem(11, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a批准入会", "&7将该玩家加入公会"));
        inventory.setItem(15, GuildGuiIcons.button(Material.REDSTONE_BLOCK, "&c拒绝申请", "&7取消该入会申请"));
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回申请列表"));
        player.openInventory(inventory);
    }

    private void openMemberActions(Player player, GuildView guild, UUID targetId) {
        GuildView.MemberView target = guild.getMember(targetId);
        if (target == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.MEMBER_ACTIONS, 0, targetId, GuildInventoryHolder.Confirm.NONE, 0L, null);
        Inventory inventory = create(holder, LIST_SIZE, "&6成员管理 · " + memberName(target));
        decorate(inventory, 0, LIST_SLOTS);

        inventory.setItem(4, GuildGuiIcons.button(Material.SKULL_ITEM, 1, "&f" + memberName(target),
                "&7职位: &f" + target.getRole(),
                "&7称号: &r" + target.getTitle(),
                "&7贡献: &f" + target.getContribution(),
                "&7今日贡献: &f" + target.getDailyContribution(),
                target.isMuted() ? "&c已禁言" : "&a未禁言"));

        boolean self = targetId.equals(player.getUniqueId());
        boolean canTitle = authorizer.can(player, guild.getId(), GuildPermissionKey.TITLE_EDIT)
                && (self || authorizer.canManage(player, guild.getId(), targetId));
        boolean canManage = !self && authorizer.canManage(player, guild.getId(), targetId);

        if (canTitle) {
            inventory.setItem(19, GuildGuiIcons.button(Material.NAME_TAG, "&d设置称号", "&7输入文字称号"));
            if (authorizer.can(player, guild.getId(), GuildPermissionKey.TITLE_COLOR)) {
                inventory.setItem(20, GuildGuiIcons.button(Material.INK_SACK, 4, "&d称号颜色", "&7选择称号颜色"));
            } else {
                inventory.setItem(20, GuildGuiIcons.unavailable("&8称号颜色", "&7需要称号颜色权限"));
            }
            if (features.isNicknameEnabled()) {
                inventory.setItem(21, GuildGuiIcons.button(Material.SIGN, "&d设置昵称", "&7输入昵称或 clear 清除"));
            } else {
                inventory.setItem(21, GuildGuiIcons.unavailable("&8设置昵称", "&7昵称功能已关闭"));
            }
        } else {
            inventory.setItem(19, GuildGuiIcons.unavailable("&8设置称号", "&7需要称号权限或更高职位"));
            inventory.setItem(20, GuildGuiIcons.unavailable("&8称号颜色", "&7需要称号权限或更高职位"));
            inventory.setItem(21, GuildGuiIcons.unavailable("&8设置昵称", "&7需要称号权限或更高职位"));
        }

        if (canManage) {
            GuildRole role = GuildRole.valueOf(target.getRole());
            GuildRole up = adjacent(role, true);
            GuildRole down = adjacent(role, false);
            if (up != null && authorizer.canSetRole(player, guild.getId(), targetId, up)) {
                inventory.setItem(28, GuildGuiIcons.button(Material.EXP_BOTTLE, "&a提升职位",
                        "&7" + role.name() + " &7-> &f" + up.name(), "&7需要二次确认"));
            } else {
                inventory.setItem(28, GuildGuiIcons.unavailable("&8提升职位", "&7无法再提升该成员"));
            }
            if (down != null && authorizer.canSetRole(player, guild.getId(), targetId, down)) {
                inventory.setItem(29, GuildGuiIcons.button(Material.GLASS_BOTTLE, "&e降低职位",
                        "&7" + role.name() + " &7-> &f" + down.name(), "&7需要二次确认"));
            } else {
                inventory.setItem(29, GuildGuiIcons.unavailable("&8降低职位", "&7无法再降低该成员"));
            }
            if (target.isMuted()) {
                inventory.setItem(30, GuildGuiIcons.button(Material.JUKEBOX, "&a解除禁言", "&7允许该成员发言"));
            } else {
                inventory.setItem(30, GuildGuiIcons.button(Material.NOTE_BLOCK, "&e禁言成员", "&7禁止该成员在公会频道发言"));
            }
            if (authorizer.canKick(player, guild.getId(), targetId)) {
                inventory.setItem(32, GuildGuiIcons.button(Material.IRON_DOOR, "&c踢出成员", "&7需要二次确认"));
            } else {
                inventory.setItem(32, GuildGuiIcons.unavailable("&8踢出成员", "&7需要踢出权限或更高职位"));
            }
            if (authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN)
                    && guild.getOwnerId().equals(player.getUniqueId())) {
                inventory.setItem(34, GuildGuiIcons.button(Material.DIAMOND, "&c转让会长", "&7需要二次确认"));
            }
        } else {
            for (int slot = 28; slot <= 34; slot++) {
                if (slot == 31 || slot == 33) continue;
                inventory.setItem(slot, GuildGuiIcons.unavailable("&8不可用", "&7需要成员管理权限或更高职位"));
            }
        }
        inventory.setItem(SLOT_SMALL_BACK + 18, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回成员列表"));
        player.openInventory(inventory);
    }

    // ---------------------------------------------------------------- settings

    private void openSettings(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.SETTINGS);
        Inventory inventory = create(holder, LIST_SIZE, "&6公会设置 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        boolean canRename = authorizer.can(player, guild.getId(), GuildPermissionKey.RENAME);
        boolean canTag = authorizer.can(player, guild.getId(), GuildPermissionKey.TAG_EDIT);
        boolean canAdmin = authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN);

        inventory.setItem(4, GuildGuiIcons.button(Material.BOOK, "&e" + guild.getName(),
                "&7当前公开状态: &f" + (guild.isPublicGuild() ? "公开" : "非公开")));

        if (canRename) {
            inventory.setItem(19, GuildGuiIcons.button(Material.NAME_TAG, "&a修改名称", "&7当前: &f" + guild.getName()));
        } else {
            inventory.setItem(19, GuildGuiIcons.unavailable("&8修改名称", "&7需要改名权限"));
        }
        if (features.isTagEnabled()) {
            if (canTag) {
                inventory.setItem(20, GuildGuiIcons.button(Material.PAPER, "&a修改标签",
                        "&7当前: &r" + guild.getTagLegacy()));
                inventory.setItem(21, GuildGuiIcons.button(Material.INK_SACK, 4, "&a标签颜色",
                        "&7当前: &f" + (guild.getTagColor().isEmpty() ? "内联格式" : guild.getTagColor()),
                        "&7选择 16 种颜色或清除"));
            } else {
                inventory.setItem(20, GuildGuiIcons.unavailable("&8修改标签", "&7需要标签权限"));
                inventory.setItem(21, GuildGuiIcons.unavailable("&8标签颜色", "&7需要标签权限"));
            }
        } else {
            inventory.setItem(20, GuildGuiIcons.unavailable("&8修改标签", "&7标签功能已关闭"));
            inventory.setItem(21, GuildGuiIcons.unavailable("&8标签颜色", "&7标签功能已关闭"));
        }
        if (features.isMotdEnabled() && canAdmin) {
            inventory.setItem(23, GuildGuiIcons.button(Material.BOOK_AND_QUILL, "&a修改公告",
                    "&7当前: &f" + (guild.getMotd().isEmpty() ? "无" : guild.getMotd())));
        } else {
            inventory.setItem(23, GuildGuiIcons.unavailable("&8修改公告",
                    features.isMotdEnabled() ? "&7需要公会管理权限" : "&7公告功能已关闭"));
        }
        if (canAdmin) {
            inventory.setItem(25, GuildGuiIcons.button(Material.LEVER, "&a公开状态",
                    "&7当前: &f" + (guild.isPublicGuild() ? "公开" : "非公开"),
                    "&7点击切换，需要二次确认"));
        } else {
            inventory.setItem(25, GuildGuiIcons.unavailable("&8公开状态", "&7需要公会管理权限"));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openTagColor(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.TAG_COLOR);
        Inventory inventory = create(holder, LIST_SIZE, "&6标签颜色");
        decorate(inventory, 0, LIST_SLOTS);

        for (int index = 0; index < LegacyColorCodec.COLORS.length(); index++) {
            String color = "&" + LegacyColorCodec.COLORS.charAt(index);
            inventory.setItem(index, GuildGuiIcons.button(Material.WOOL, 1, color + "颜色 " + color,
                    "&7点击应用 " + color));
        }
        inventory.setItem(16, GuildGuiIcons.button(Material.BARRIER, "&7清除颜色", "&7恢复标签内联格式"));
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会设置"));
        player.openInventory(inventory);
    }

    private void openPermissions(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.PERMISSIONS);
        Inventory inventory = create(holder, LIST_SIZE, "&6角色权限 · " + guild.getName());
        decorate(inventory, 0, LIST_SLOTS);

        GuildPermissionKey[] keys = GuildPermissionKey.values();
        for (int index = 0; index < keys.length && index < LIST_SLOTS; index++) {
            GuildPermissionKey key = keys[index];
            GuildRole minimum;
            try {
                minimum = service.getPermissionMinimumRole(guild.getId(), key);
            } catch (GuildServiceException missing) {
                minimum = key.getDefaultMinimumRole();
            }
            holder.setValue(index, key.name());
            inventory.setItem(index, GuildGuiIcons.button(Material.ENCHANTED_BOOK, "&e" + key.name(),
                    "&7当前最低角色: &f" + (minimum == null ? "未知" : minimum.name()),
                    "&7默认: &f" + key.getDefaultMinimumRole().name(),
                    "&a左键上调 / &c右键下调"));
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openTitleEditor(Player player, GuildView guild, UUID targetId) {
        GuildView.MemberView target = guild.getMember(targetId);
        if (target == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.TITLE_EDIT, 0, targetId, GuildInventoryHolder.Confirm.NONE, 0L, null);
        Inventory inventory = create(holder, SMALL_SIZE, "&6称号编辑 · " + memberName(target));
        decorate(inventory, 0, SMALL_SIZE);

        inventory.setItem(4, GuildGuiIcons.button(Material.NAME_TAG, "&b当前称号",
                "&7" + target.getTitle(),
                "&7格式: &f" + target.getTitlePlain()));
        inventory.setItem(11, GuildGuiIcons.button(Material.SIGN, "&a设置文字称号", "&7输入称号文字",
                "&7含 & 颜色码需要称号颜色权限"));
        inventory.setItem(13, GuildGuiIcons.button(Material.INK_SACK, 4, "&a设置称号颜色", "&7选择颜色"));
        inventory.setItem(15, GuildGuiIcons.button(Material.PAPER, "&c清除自定义称号", "&7恢复默认职位称号"));
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回成员管理"));
        player.openInventory(inventory);
    }

    private void openTitleColor(Player player, GuildView guild, UUID targetId) {
        GuildView.MemberView target = guild.getMember(targetId);
        if (target == null) {
            messages.send(player, "error.not-found");
            return;
        }
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.TITLE_COLOR, 0, targetId, GuildInventoryHolder.Confirm.NONE, 0L, null);
        Inventory inventory = create(holder, LIST_SIZE, "&6称号颜色");
        decorate(inventory, 0, LIST_SLOTS);

        for (int index = 0; index < LegacyColorCodec.COLORS.length(); index++) {
            String color = "&" + LegacyColorCodec.COLORS.charAt(index);
            inventory.setItem(index, GuildGuiIcons.button(Material.WOOL, 1, color + "颜色 " + color,
                    "&7点击应用 " + color));
        }
        inventory.setItem(16, GuildGuiIcons.button(Material.BARRIER, "&7清除颜色", "&7恢复无格式称号"));
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回称号编辑"));
        player.openInventory(inventory);
    }

    private void openUpgrade(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.UPGRADE);
        Inventory inventory = create(holder, SMALL_SIZE, "&6公会升级");
        decorate(inventory, 0, SMALL_SIZE);

        boolean canAdmin = authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN);
        long required;
        try {
            required = upgradeRules.requiredExperienceForNextLevel(guild.getLevel());
        } catch (IllegalArgumentException invalid) {
            required = -1L;
        }
        inventory.setItem(4, GuildGuiIcons.button(Material.EXP_BOTTLE, "&a当前等级 &f" + guild.getLevel(),
                "&7经验: &f" + guild.getExperience(),
                "&7最高等级: &f" + upgradeRules.getMaxLevel()));
        if (required < 0L) {
            inventory.setItem(11, GuildGuiIcons.unavailable("&8已满级", "&7当前等级无法继续升级"));
        } else {
            inventory.setItem(11, GuildGuiIcons.button(Material.PAPER, "&e升级需求",
                    "&7需要经验: &f" + required,
                    "&7当前经验: &f" + guild.getExperience(),
                    "&7升级费用: &f" + upgradeRules.getMoneyCost() + " " + safeCurrencyName()));
            if (!canAdmin) {
                inventory.setItem(15, GuildGuiIcons.unavailable("&8确认升级", "&7需要公会管理权限"));
            } else if (guild.getExperience() < required) {
                inventory.setItem(15, GuildGuiIcons.unavailable("&8确认升级", "&7公会经验不足"));
            } else if (upgradeRules.getMoneyCost() > 0L && !economyAvailable()) {
                inventory.setItem(15, GuildGuiIcons.unavailable("&8确认升级", "&7经济系统不可用"));
            } else {
                inventory.setItem(15, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认升级",
                        "&7将从你的余额扣除 " + upgradeRules.getMoneyCost() + " " + safeCurrencyName(),
                        "&7需要二次确认"));
            }
        }
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openChat(Player player, GuildView guild) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), guild.getId(),
                GuildInventoryHolder.Action.CHAT);
        Inventory inventory = create(holder, SMALL_SIZE, "&6公会聊天");
        decorate(inventory, 0, SMALL_SIZE);

        if (!features.isChatEnabled()) {
            inventory.setItem(13, GuildGuiIcons.unavailable("&8聊天功能已关闭"));
            inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回"));
            player.openInventory(inventory);
            return;
        }
        boolean guildChat = chatState.isGuildChat(player.getUniqueId());
        boolean officerChat = chatState.isOfficerChat(player.getUniqueId());
        GuildView.MemberView self = guild.getMember(player.getUniqueId());
        boolean officer = self != null && self.getRoleLevel() >= 1;

        inventory.setItem(10, GuildGuiIcons.button(guildChat ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                "&e公会频道: " + onOff(guildChat), "&7点击切换普通聊天是否进入公会频道"));
        inventory.setItem(12, officer
                ? GuildGuiIcons.button(officerChat ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                        "&e管理频道: " + onOff(officerChat), "&7点击切换普通聊天是否进入管理频道")
                : GuildGuiIcons.unavailable("&8管理频道", "&7需要管理职位"));
        inventory.setItem(14, GuildGuiIcons.button(Material.SIGN, "&a发送公会消息", "&7输入一条公会频道消息"));
        inventory.setItem(16, officer
                ? GuildGuiIcons.button(Material.SIGN, "&c发送管理消息", "&7输入一条管理频道消息")
                : GuildGuiIcons.unavailable("&8发送管理消息", "&7需要管理职位"));
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openPersonal(Player player) {
        PlayerSettings settings = safeCachedSettings(player);
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), 0L,
                GuildInventoryHolder.Action.PERSONAL);
        Inventory inventory = create(holder, SMALL_SIZE, "&6个人设置");
        decorate(inventory, 0, SMALL_SIZE);

        inventory.setItem(11, GuildGuiIcons.button(
                settings.isGuildInvites() ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                "&e公会邀请: " + onOff(settings.isGuildInvites()),
                "&7关闭后其他公会无法邀请你"));
        if (features.isNotificationEnabled()) {
            inventory.setItem(13, GuildGuiIcons.button(
                    settings.isJoinNotifications() ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                    "&e上下线通知: " + onOff(settings.isJoinNotifications()),
                    "&7关闭后不接收成员上下线提示"));
        } else {
            inventory.setItem(13, GuildGuiIcons.unavailable("&8上下线通知", "&7通知功能已关闭"));
        }
        inventory.setItem(SLOT_SMALL_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);

        // Refresh from storage once so the page never presents a guess as the stored value.
        operations.loadPlayerSettings(player.getUniqueId()).whenComplete((loaded, failure) -> {
            if (failure != null || loaded == null || !operations.isRunningOnPrimaryThread()) return;
            if (!player.isOnline()) return;
            if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuildInventoryHolder)) return;
            GuildInventoryHolder open = (GuildInventoryHolder) player.getOpenInventory().getTopInventory().getHolder();
            if (open.getAction() == GuildInventoryHolder.Action.PERSONAL
                    && open.getViewerId().equals(player.getUniqueId())) {
                openPersonal(player);
            }
        });
    }

    private void openHelp(Player player) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(), 0L,
                GuildInventoryHolder.Action.HELP);
        Inventory inventory = create(holder, LIST_SIZE, "&6帮助");
        decorate(inventory, 0, LIST_SLOTS);

        String[] keys = {"help.line", "help.line2", "help.line3", "help.line4"};
        for (int index = 0; index < keys.length; index++) {
            inventory.setItem(19 + index, GuildGuiIcons.button(Material.PAPER, messages.get(keys[index])));
        }
        inventory.setItem(28, GuildGuiIcons.button(Material.BOOK, "&e面板操作",
                "&7点击物品执行对应操作",
                "&7文本输入通过聊天框完成，输入 cancel 取消",
                "&7列表页使用箭头翻页"));
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回上一页"));
        inventory.setItem(SLOT_CLOSE, GuildGuiIcons.button(Material.BARRIER, "&7关闭"));
        player.openInventory(inventory);
    }

    private void openConfirm(Player player, GuildView guild, GuildInventoryHolder.Confirm confirm,
                             UUID targetId, long amount, String detail) {
        GuildInventoryHolder holder = new GuildInventoryHolder(player.getUniqueId(),
                guild == null ? 0L : guild.getId(), GuildInventoryHolder.Action.CONFIRM, 0, targetId,
                confirm, amount, detail);
        Inventory inventory = create(holder, SMALL_SIZE, "&6确认操作");
        decorate(inventory, 0, SMALL_SIZE);

        List<String> lore = new ArrayList<String>();
        lore.add("&7操作: &f" + describe(confirm));
        if (guild != null) lore.add("&7公会: &f" + guild.getName() + " &8#" + guild.getId());
        if (targetId != null) lore.add("&7目标: &f" + displayName(targetId));
        if (amount > 0L) lore.add("&7金额: &f" + amount);
        if (detail != null) lore.add("&7说明: &f" + detail);
        lore.add("&c该操作提交后无法通过面板撤销。");
        inventory.setItem(4, GuildGuiIcons.button(Material.PAPER, "&e请确认", lore.toArray(new String[lore.size()])));
        inventory.setItem(11, GuildGuiIcons.button(Material.EMERALD_BLOCK, "&a确认执行", "&7点击提交该操作"));
        inventory.setItem(15, GuildGuiIcons.button(Material.REDSTONE_BLOCK, "&c取消", "&7返回上一页"));
        player.openInventory(inventory);
    }

    // ------------------------------------------------------------------ clicks

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof GuildInventoryHolder)) return;
        // Every interaction with a guild menu is cancelled: no dragging, shift-click,
        // number-key swap or collection can move items in or out of the menu.
        event.setCancelled(true);
        GuildInventoryHolder holder = (GuildInventoryHolder) event.getView().getTopInventory().getHolder();
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) return;
        Player player = (Player) event.getWhoClicked();
        if (!holder.getViewerId().equals(player.getUniqueId())) return;
        try {
            dispatch(player, holder, event.getRawSlot(), event.isRightClick());
        } catch (GuildServiceException exception) {
            player.closeInventory();
            player.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + exception.getMessage());
        } catch (IllegalArgumentException exception) {
            player.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + exception.getMessage());
        } catch (RuntimeException exception) {
            player.closeInventory();
            messages.send(player, "error.storage");
        }
    }

    /** Blocks every drag that would touch a guild menu. */
    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GuildInventoryHolder) {
            event.setCancelled(true);
        }
    }

    /** The plugin's single chat consumer for guarded GUI text input. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        input.handleAsyncChat(event);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        input.clearAll(event.getPlayer().getUniqueId());
    }

    private void dispatch(Player player, GuildInventoryHolder holder, int slot, boolean rightClick) {
        switch (holder.getAction()) {
            case ROOT: clickRoot(player, holder, slot); break;
            case INVITATION: clickInvitation(player, holder, slot); break;
            case MAIN: clickMain(player, holder, slot); break;
            case BROWSE: clickBrowse(player, holder, slot); break;
            case DETAIL: clickDetail(player, holder, slot); break;
            case MEMBERS: clickMembers(player, holder, slot); break;
            case MEMBER_ACTIONS: clickMemberActions(player, holder, slot); break;
            case ONLINE: clickListNavigation(player, holder, slot, false); break;
            case TOP: clickListNavigation(player, holder, slot, false); break;
            case REQUESTS: clickRequests(player, holder, slot); break;
            case REQUEST_ACTIONS: clickRequestActions(player, holder, slot); break;
            case SETTINGS: clickSettings(player, holder, slot); break;
            case TAG_COLOR: clickTagColor(player, holder, slot); break;
            case PERMISSIONS: clickPermissions(player, holder, slot, rightClick); break;
            case TITLE_EDIT: clickTitleEditor(player, holder, slot); break;
            case TITLE_COLOR: clickTitleColor(player, holder, slot); break;
            case BANK: clickBank(player, holder, slot); break;
            case UPGRADE: clickUpgrade(player, holder, slot); break;
            case ACTIVITY: clickListNavigation(player, holder, slot, false); break;
            case CHAT: clickChat(player, holder, slot); break;
            case PERSONAL: clickPersonal(player, holder, slot); break;
            case CONFIRM: clickConfirm(player, holder, slot); break;
            case HELP: clickHelp(player, holder, slot); break;
            default: break;
        }
    }

    private void clickInvitation(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == SLOT_SMALL_BACK) {
            openRoot(player);
            return;
        }
        RequestRegistry.PendingEntry invitation = safeInvitation(player);
        if (invitation == null || invitation.getGuildId() != holder.getGuildId()) {
            messages.send(player, "error.not-found");
            openRoot(player);
            return;
        }
        if (slot == 11) {
            acceptInvitation(player);
        } else if (slot == 15) {
            declineInvitation(player);
        }
    }

    private void clickRoot(Player player, GuildInventoryHolder holder, int slot) {
        switch (slot) {
            case 19:
                if (!player.hasPermission("guild.create") && !player.hasPermission("guild.admin")) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                requestCreateName(player);
                break;
            case 20: openBrowse(player, 0); break;
            case 21: requestGuildSearch(player, 0); break;
            case 22: openInvitation(player); break;
            case 23: cancelJoinRequest(player); break;
            case 31: openPersonal(player); break;
            case 45: openHelp(player); break;
            case 53: player.closeInventory(); break;
            default: break;
        }
    }

    private void clickMain(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        switch (slot) {
            case 19: openMembers(player, guild, 0); break;
            case 20: openOnline(player, guild); break;
            case 21: openTop(player, guild); break;
            case 22: openMembers(player, guild, 0); break;
            case 23: requestInvite(player, guild); break;
            case 24: openRequests(player, guild, 0); break;
            case 25: openSettings(player, guild); break;
            case 26: openPermissions(player, guild); break;
            case 28: openBank(player, guild); break;
            case 29: openUpgrade(player, guild); break;
            case 30: openActivity(player, guild); break;
            case 31: openChat(player, guild); break;
            case 32: openPersonal(player); break;
            case 33: openDetail(player, guild.getId(), 0); break;
            case 34: openBrowse(player, 0); break;
            case 47:
                if (guild.getOwnerId().equals(player.getUniqueId())) {
                    openConfirm(player, guild, GuildInventoryHolder.Confirm.DISBAND, null, 0L,
                            "解散后成员、银行余额与待发奖励一并移除");
                } else {
                    openConfirm(player, guild, GuildInventoryHolder.Confirm.LEAVE, null, 0L,
                            "退出后需重新申请才能回到该公会");
                }
                break;
            case 45: openHelp(player); break;
            case 53: player.closeInventory(); break;
            default: break;
        }
    }

    private void clickBrowse(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == SLOT_SEARCH) {
            requestGuildSearch(player, holder.getPage());
            return;
        }
        if (clickListNavigation(player, holder, slot, true)) return;
        Long guildId = holder.getGuild(slot);
        if (guildId == null) return;
        openDetail(player, guildId.longValue(), holder.getPage());
    }

    private void clickDetail(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == SLOT_BACK) { openBrowse(player, holder.getPage()); return; }
        if (slot == SLOT_CLOSE) { player.closeInventory(); return; }
        if (slot != 31) return;
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild != null) { openMain(player, guild); return; }
        GuildView target = safeFind(holder.getGuildId());
        if (target == null) { messages.send(player, "error.not-found"); return; }
        if (safeOwnGuild(player) != null) { messages.send(player, "error.no-permission"); return; }
        requests.joinOrRequest(player, target, joined -> openMain(player));
    }

    private void clickMembers(Player player, GuildInventoryHolder holder, int slot) {
        if (clickListNavigation(player, holder, slot, true)) return;
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        UUID target = holder.getMember(slot);
        if (target == null) return;
        openMemberActions(player, guild, target);
    }

    private void clickMemberActions(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        UUID targetId = holder.getTargetId();
        if (slot == SLOT_SMALL_BACK + 18) { openMembers(player, guild, 0); return; }
        if (targetId == null) { messages.send(player, "error.not-found"); return; }
        GuildView.MemberView target = guild.getMember(targetId);
        if (target == null) { messages.send(player, "error.not-found"); return; }
        boolean self = targetId.equals(player.getUniqueId());
        switch (slot) {
            case 19: requestTitleText(player, guild, targetId); break;
            case 20:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_COLOR, messages)) return;
                if (!self && !authorizer.canManage(player, guild.getId(), targetId)) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                openTitleColor(player, guild, targetId);
                break;
            case 21: requestNickname(player, guild, targetId); break;
            case 28:
                confirmRoleChange(player, guild, targetId, true);
                break;
            case 29:
                confirmRoleChange(player, guild, targetId, false);
                break;
            case 30:
                if (!authorizer.canManage(player, guild.getId(), targetId)) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                openConfirm(player, guild, target.isMuted() ? GuildInventoryHolder.Confirm.UNMUTE
                        : GuildInventoryHolder.Confirm.MUTE, targetId, 0L,
                        target.isMuted() ? "解除该成员的禁言" : "禁止该成员在公会频道发言");
                break;
            case 32:
                if (!authorizer.canKick(player, guild.getId(), targetId)) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                openConfirm(player, guild, GuildInventoryHolder.Confirm.KICK, targetId, 0L,
                        "将该成员移出公会");
                break;
            case 34:
                if (!authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN)
                        || !guild.getOwnerId().equals(player.getUniqueId())) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                openConfirm(player, guild, GuildInventoryHolder.Confirm.TRANSFER, targetId, 0L,
                        "将会长转让给该成员，你会降为管理");
                break;
            default: break;
        }
    }

    private void clickRequests(Player player, GuildInventoryHolder holder, int slot) {
        if (clickListNavigation(player, holder, slot, true)) return;
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        UUID target = holder.getMember(slot);
        if (target == null) return;
        openRequestActions(player, guild, target);
    }

    private void clickRequestActions(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_SMALL_BACK) { openRequests(player, guild, 0); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        UUID targetId = holder.getTargetId();
        if (targetId == null) { messages.send(player, "error.not-found"); return; }
        if (slot == 11) {
            final long guildId = guild.getId();
            run(player, operations.acceptJoinRequest(guildId, targetId), "guild.request-accepted",
                    displayName(targetId), () -> {
                        GuildView current = safeFind(guildId);
                        if (current == null) { openRoot(player); return; }
                        openRequests(player, current, 0);
                    });
        } else if (slot == 15) {
            service.rejectJoinRequest(guild.getId(), targetId);
            messages.send(player, "guild.request-cancelled");
            openRequests(player, guild, 0);
        }
    }

    private void clickSettings(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        switch (slot) {
            case 19:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.RENAME, messages)) return;
                requestRename(player, guild);
                break;
            case 20:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
                requestTag(player, guild);
                break;
            case 21:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
                openTagColor(player, guild);
                break;
            case 23:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                requestMotd(player, guild);
                break;
            case 25:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                openConfirm(player, guild, GuildInventoryHolder.Confirm.SET_PUBLIC, null, 0L,
                        guild.isPublicGuild() ? "切换为非公开，加入需要申请" : "切换为公开，任何人可直接加入");
                break;
            case SLOT_BACK: openMain(player, guild); break;
            default: break;
        }
    }

    private void clickTagColor(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_BACK) { openSettings(player, guild); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
        if (slot >= 0 && slot < LegacyColorCodec.COLORS.length()) {
            final String color = "&" + LegacyColorCodec.COLORS.charAt(slot);
            run(player, operations.setTagColor(guild.getId(), color), "guild.tagcolor-set",
                    color, () -> refreshSettings(player, guild.getId()));
            return;
        }
        if (slot == 16) {
            run(player, operations.setTagColor(guild.getId(), ""), "guild.tagcolor-cleared",
                    null, () -> refreshSettings(player, guild.getId()));
        }
    }

    private void clickPermissions(Player player, GuildInventoryHolder holder, int slot, boolean rightClick) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_BACK) { openMain(player, guild); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        String raw = holder.getValue(slot);
        if (raw == null) return;
        GuildPermissionKey key;
        try {
            key = GuildPermissionKey.valueOf(raw);
        } catch (IllegalArgumentException unknown) {
            return;
        }
        GuildRole current;
        try {
            current = service.getPermissionMinimumRole(guild.getId(), key);
        } catch (GuildServiceException missing) {
            current = key.getDefaultMinimumRole();
        }
        GuildRole next = stepRole(current, rightClick ? -1 : 1);
        run(player, operations.setPermissionMinimumRole(guild.getId(), key, next), "guild.permission-set",
                null, () -> refreshPermissions(player, guild.getId()));
    }

    private void clickTitleEditor(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        UUID targetId = holder.getTargetId();
        if (slot == SLOT_SMALL_BACK) { openMemberActions(player, guild, targetId); return; }
        if (targetId == null) { messages.send(player, "error.not-found"); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_EDIT, messages)) return;
        if (!targetId.equals(player.getUniqueId()) && !authorizer.canManage(player, guild.getId(), targetId)) {
            messages.send(player, "error.no-permission");
            return;
        }
        switch (slot) {
            case 11: requestTitleText(player, guild, targetId); break;
            case 13:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_COLOR, messages)) return;
                openTitleColor(player, guild, targetId);
                break;
            case 15:
                run(player, operations.setTitle(guild.getId(), targetId, MemberTitle.clear()), "guild.title-set",
                        null, () -> refreshTitleEditor(player, guild.getId(), targetId));
                break;
            default: break;
        }
    }

    private void clickTitleColor(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        UUID targetId = holder.getTargetId();
        if (slot == SLOT_BACK) { openTitleEditor(player, guild, targetId); return; }
        if (targetId == null) { messages.send(player, "error.not-found"); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_COLOR, messages)) return;
        if (!targetId.equals(player.getUniqueId()) && !authorizer.canManage(player, guild.getId(), targetId)) {
            messages.send(player, "error.no-permission");
            return;
        }
        String formatting = slot >= 0 && slot < LegacyColorCodec.COLORS.length()
                ? "&" + LegacyColorCodec.COLORS.charAt(slot) : (slot == 16 ? "" : null);
        if (formatting == null) return;
        run(player, operations.setTitleFormatting(guild.getId(), targetId, formatting), "guild.title-set",
                null, () -> refreshTitleEditor(player, guild.getId(), targetId));
    }

    private void clickBank(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_SMALL_BACK) { openMain(player, guild); return; }
        if (!features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        if (slot == 11) {
            if (!economyAvailable()) { messages.send(player, "error.economy-unavailable"); return; }
            requestAmount(player, guild, GuildGuiInput.Purpose.DEPOSIT);
        } else if (slot == 15) {
            if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
            if (!economyAvailable()) { messages.send(player, "error.economy-unavailable"); return; }
            requestAmount(player, guild, GuildGuiInput.Purpose.WITHDRAW);
        }
    }

    private void clickUpgrade(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_SMALL_BACK) { openMain(player, guild); return; }
        if (slot != 15) return;
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        long required;
        try {
            required = upgradeRules.requiredExperienceForNextLevel(guild.getLevel());
        } catch (IllegalArgumentException maxed) {
            messages.send(player, "error.feature-disabled");
            return;
        }
        if (guild.getExperience() < required) { messages.send(player, "error.no-permission"); return; }
        openConfirm(player, guild, GuildInventoryHolder.Confirm.UPGRADE, null,
                upgradeRules.getMoneyCost(), "等级 " + guild.getLevel() + " -> " + (guild.getLevel() + 1)
                        + "，消耗经验 " + required);
    }

    private void clickChat(Player player, GuildInventoryHolder holder, int slot) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        if (slot == SLOT_SMALL_BACK) { openMain(player, guild); return; }
        if (!features.isChatEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView.MemberView self = guild.getMember(player.getUniqueId());
        boolean officer = self != null && self.getRoleLevel() >= 1;
        switch (slot) {
            case 10: {
                boolean enabled = chatState.toggleGuild(player.getUniqueId());
                messages.send(player, enabled ? "guild.chat-on" : "guild.chat-off");
                openChat(player, guild);
                break;
            }
            case 12: {
                if (!officer) { messages.send(player, "error.no-permission"); return; }
                boolean enabled = chatState.toggleOfficer(player.getUniqueId());
                messages.send(player, enabled ? "guild.officerchat-on" : "guild.officerchat-off");
                openChat(player, guild);
                break;
            }
            case 14: requestChatMessage(player, guild, false); break;
            case 16:
                if (!officer) { messages.send(player, "error.no-permission"); return; }
                requestChatMessage(player, guild, true);
                break;
            default: break;
        }
    }

    private void clickPersonal(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == SLOT_SMALL_BACK) { openMain(player); return; }
        if (slot == 11) {
            run(player, operations.togglePlayerSetting(player.getUniqueId(),
                    com.guild.bukkit.service.PlayerSettingsService.Preference.INVITES),
                    null, null, () -> openPersonal(player));
        } else if (slot == 13) {
            if (!features.isNotificationEnabled()) { messages.send(player, "error.feature-disabled"); return; }
            run(player, operations.togglePlayerSetting(player.getUniqueId(),
                    com.guild.bukkit.service.PlayerSettingsService.Preference.JOIN_NOTIFICATIONS),
                    null, null, () -> openPersonal(player));
        }
    }

    private void clickConfirm(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == 15) {
            backFromConfirm(player, holder);
            return;
        }
        if (slot != 11) return;
        executeConfirm(player, holder);
    }

    private void clickHelp(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == SLOT_BACK) { openMain(player); return; }
        if (slot == SLOT_CLOSE) { player.closeInventory(); return; }
    }

    /** Shared list navigation; returns true when the click was a navigation slot. */
    private boolean clickListNavigation(Player player, GuildInventoryHolder holder, int slot, boolean hasNextPage) {
        switch (slot) {
            case SLOT_PREV:
                if (hasNextPage) reopen(player, holder, holder.getPage() - 1);
                return true;
            case SLOT_NEXT:
                if (hasNextPage) reopen(player, holder, holder.getPage() + 1);
                return true;
            case SLOT_BACK:
                if (holder.getAction() == GuildInventoryHolder.Action.BROWSE) {
                    openMain(player);
                } else {
                    GuildView guild = safeOwnGuild(player);
                    if (guild == null) openMain(player); else openMain(player, guild);
                }
                return true;
            case SLOT_PAGE:
                return true;
            default:
                return false;
        }
    }

    private void reopen(Player player, GuildInventoryHolder holder, int page) {
        int target = page < 0 ? 0 : page;
        GuildView guild = holder.getGuildId() <= 0L ? null : safeFind(holder.getGuildId());
        switch (holder.getAction()) {
            case BROWSE: openBrowse(player, target); break;
            case MEMBERS: if (guild != null) openMembers(player, guild, target); break;
            case REQUESTS: if (guild != null) openRequests(player, guild, target); break;
            default: break;
        }
    }

    // --------------------------------------------------------------- confirm

    private void backFromConfirm(Player player, GuildInventoryHolder holder) {
        GuildView guild = holder.getGuildId() <= 0L ? null : safeOwnGuild(player);
        if (guild == null || guild.getId() != holder.getGuildId()) {
            openMain(player);
            return;
        }
        if (holder.getTargetId() != null) {
            openMemberActions(player, guild, holder.getTargetId());
            return;
        }
        if (holder.getConfirm() == GuildInventoryHolder.Confirm.UPGRADE) {
            openUpgrade(player, guild);
            return;
        }
        if (holder.getConfirm() == GuildInventoryHolder.Confirm.WITHDRAW) {
            openBank(player, guild);
            return;
        }
        if (holder.getConfirm() == GuildInventoryHolder.Confirm.SET_PUBLIC) {
            openSettings(player, guild);
            return;
        }
        openMain(player, guild);
    }

    private void executeConfirm(Player player, GuildInventoryHolder holder) {
        GuildView guild = requireOwnGuild(player, holder.getGuildId());
        if (guild == null) return;
        GuildInventoryHolder.Confirm confirm = holder.getConfirm();
        UUID targetId = holder.getTargetId();
        long amount = holder.getAmount();
        switch (confirm) {
            case LEAVE:
                run(player, operations.leave(player.getUniqueId()), "guild.left", null, () -> openMain(player));
                break;
            case DISBAND:
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                run(player, operations.disband(guild.getId()), "guild.disbanded", null, () -> openMain(player));
                break;
            case TRANSFER: {
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                if (targetId == null || guild.getMember(targetId) == null) { messages.send(player, "error.not-found"); return; }
                run(player, operations.transferOwnership(guild.getId(), targetId), "guild.transferred",
                        displayName(targetId), () -> refreshMain(player, guild.getId()));
                break;
            }
            case KICK: {
                if (targetId == null || guild.getMember(targetId) == null) { messages.send(player, "error.not-found"); return; }
                if (!authorizer.canKick(player, guild.getId(), targetId)) { messages.send(player, "error.no-permission"); return; }
                run(player, operations.kick(guild.getId(), targetId), "guild.kicked",
                        displayName(targetId), () -> refreshMembers(player, guild.getId()));
                break;
            }
            case PROMOTE:
            case DEMOTE: {
                if (targetId == null || guild.getMember(targetId) == null) { messages.send(player, "error.not-found"); return; }
                GuildView.MemberView target = guild.getMember(targetId);
                GuildRole current = GuildRole.valueOf(target.getRole());
                GuildRole next = adjacent(current, confirm == GuildInventoryHolder.Confirm.PROMOTE);
                if (next == null || !authorizer.canSetRole(player, guild.getId(), targetId, next)) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                run(player, operations.changeRole(guild.getId(), targetId, next), "guild.role-changed",
                        displayName(targetId), () -> refreshMemberActions(player, guild.getId(), targetId));
                break;
            }
            case MUTE:
            case UNMUTE: {
                if (targetId == null || guild.getMember(targetId) == null) { messages.send(player, "error.not-found"); return; }
                if (!authorizer.canManage(player, guild.getId(), targetId)) { messages.send(player, "error.no-permission"); return; }
                boolean muted = confirm == GuildInventoryHolder.Confirm.MUTE;
                run(player, operations.setMuted(guild.getId(), targetId, muted), "guild.muted",
                        null, () -> refreshMemberActions(player, guild.getId(), targetId));
                break;
            }
            case WITHDRAW: {
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                if (amount <= 0L) { messages.send(player, "error.invalid-number"); return; }
                if (!economyAvailable()) { messages.send(player, "error.economy-unavailable"); return; }
                if (guild.getBankBalance() < amount) {
                    player.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + "公会银行余额不足。");
                    return;
                }
                run(player, operations.withdraw(guild.getId(), player.getUniqueId(), amount, economy),
                        "guild.withdrawn", Long.valueOf(amount), () -> refreshBank(player, guild.getId()));
                break;
            }
            case UPGRADE: {
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                run(player, operations.upgrade(guild.getId(), player.getUniqueId(), upgradeRules, economy),
                        "guild.upgraded", null, () -> refreshMain(player, guild.getId()));
                break;
            }
            case SET_PUBLIC: {
                if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
                run(player, operations.setPublic(guild.getId(), !guild.isPublicGuild()), "guild.public-set",
                        null, () -> refreshSettings(player, guild.getId()));
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ input

    private void requestCreateName(final Player player) {
        input.request(player, GuildGuiInput.Purpose.CREATE_NAME, 0L, (viewer, session, text) -> {
            // Re-checked at submit time: the permission may have been revoked meanwhile.
            if (!viewer.hasPermission("guild.create") && !viewer.hasPermission("guild.admin")) {
                messages.send(viewer, "error.no-permission");
                return;
            }
            if (safeOwnGuild(viewer) != null) {
                messages.send(viewer, "error.no-permission");
                return;
            }
            operations.create(viewer.getUniqueId(), text).whenComplete((created, failure) -> {
                if (!operations.isRunningOnPrimaryThread() || !viewer.isOnline()) return;
                if (failure != null) { requests.reportFailure(viewer, failure); return; }
                messages.send(viewer, "guild.created", created.getName());
                openMain(viewer);
            });
        });
    }

    private void requestInvite(final Player player, final GuildView guild) {
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        input.request(player, GuildGuiInput.Purpose.INVITE_PLAYER, guild.getId(), (viewer, session, text) -> {
            OfflinePlayer target = Bukkit.getOfflinePlayer(text);
            final UUID targetId = target.getUniqueId();
            operations.acceptsGuildInvites(targetId).whenComplete((accepts, failure) -> {
                if (!operations.isRunningOnPrimaryThread() || !viewer.isOnline()) return;
                if (failure != null) { requests.reportFailure(viewer, failure); return; }
                GuildView current = safeOwnGuild(viewer);
                if (current == null || current.getId() != guild.getId()) {
                    messages.send(viewer, "error.no-permission");
                    return;
                }
                if (!authorizer.require(viewer, current.getId(), GuildPermissionKey.INVITE, messages)) return;
                if (!accepts.booleanValue()) {
                    messages.send(viewer, "guild.invite-disabled", displayName(targetId));
                    return;
                }
                try {
                    service.invite(current.getId(), targetId);
                } catch (GuildServiceException failed) {
                    viewer.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + failed.getMessage());
                    return;
                }
                messages.send(viewer, "guild.invited", displayName(targetId));
                Player online = Bukkit.getPlayer(targetId);
                if (online != null && online.isOnline()) messages.send(online, "guild.invite-received", current.getName());
                refreshMain(viewer, current.getId());
            });
        });
    }

    private void requestRename(final Player player, final GuildView guild) {
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.RENAME, messages)) return;
        input.request(player, GuildGuiInput.Purpose.RENAME, guild.getId(), (viewer, session, text) -> {
            GuildView current = recheck(viewer, guild.getId(), GuildPermissionKey.RENAME);
            if (current == null) return;
            run(viewer, operations.rename(current.getId(), text), "guild.renamed", text,
                    () -> refreshSettings(viewer, guild.getId()));
        });
    }

    private void requestTag(final Player player, final GuildView guild) {
        if (!features.isTagEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
        input.request(player, GuildGuiInput.Purpose.TAG, guild.getId(), (viewer, session, text) -> {
            if (!recheckFeature(viewer, GuildFeatures.Feature.TAG)) return;
            GuildView current = recheck(viewer, guild.getId(), GuildPermissionKey.TAG_EDIT);
            if (current == null) return;
            run(viewer, operations.setTag(current.getId(), text), "guild.tag-set", null,
                    () -> refreshSettings(viewer, guild.getId()));
        });
    }

    private void requestMotd(final Player player, final GuildView guild) {
        if (!features.isMotdEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        input.request(player, GuildGuiInput.Purpose.MOTD, guild.getId(), (viewer, session, text) -> {
            if (!recheckFeature(viewer, GuildFeatures.Feature.MOTD)) return;
            GuildView current = recheck(viewer, guild.getId(), GuildPermissionKey.ADMIN);
            if (current == null) return;
            run(viewer, operations.setMotd(current.getId(), text), "guild.motd-set", null,
                    () -> refreshSettings(viewer, guild.getId()));
        });
    }

    private void requestTitleText(final Player player, final GuildView guild, final UUID targetId) {
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_EDIT, messages)) return;
        if (!targetId.equals(player.getUniqueId()) && !authorizer.canManage(player, guild.getId(), targetId)) {
            messages.send(player, "error.no-permission");
            return;
        }
        input.request(player, GuildGuiInput.Purpose.TITLE_TEXT, guild.getId(), targetId,
                (viewer, session, text) -> {
                    GuildView current = recheckMember(viewer, guild.getId(), targetId,
                            GuildPermissionKey.TITLE_EDIT);
                    if (current == null) return;
                    if (text.indexOf('&') >= 0 && !authorizer.require(viewer, current.getId(),
                            GuildPermissionKey.TITLE_COLOR, messages)) {
                        return;
                    }
                    run(viewer, operations.setTitleText(current.getId(), targetId, text), "guild.title-set",
                            null, () -> refreshTitleEditor(viewer, guild.getId(), targetId));
                });
    }

    private void requestNickname(final Player player, final GuildView guild, final UUID targetId) {
        if (!features.isNicknameEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_EDIT, messages)) return;
        if (!targetId.equals(player.getUniqueId()) && !authorizer.canManage(player, guild.getId(), targetId)) {
            messages.send(player, "error.no-permission");
            return;
        }
        input.request(player, GuildGuiInput.Purpose.NICKNAME, guild.getId(), targetId,
                (viewer, session, text) -> {
                    if (!recheckFeature(viewer, GuildFeatures.Feature.NICKNAME)) return;
                    GuildView current = recheckMember(viewer, guild.getId(), targetId,
                            GuildPermissionKey.TITLE_EDIT);
                    if (current == null) return;
                    String nickname = "clear".equalsIgnoreCase(text) ? null : text;
                    run(viewer, operations.setNickname(current.getId(), targetId, nickname), "guild.nickname-set",
                            displayName(targetId), () -> refreshMemberActions(viewer, guild.getId(), targetId));
                });
    }

    private void requestAmount(final Player player, final GuildView guild, final GuildGuiInput.Purpose purpose) {
        boolean withdraw = purpose == GuildGuiInput.Purpose.WITHDRAW;
        if (withdraw && !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        input.request(player, purpose, guild.getId(), (viewer, session, text) -> {
            if (!recheckFeature(viewer, GuildFeatures.Feature.BANK)) return;
            GuildView current = recheck(viewer, guild.getId(),
                    withdraw ? GuildPermissionKey.ADMIN : null);
            if (current == null) return;
            long amount = parseAmount(viewer, text);
            if (amount <= 0L) return;
            if (!economyAvailable()) { messages.send(viewer, "error.economy-unavailable"); return; }
            if (!withdraw) {
                run(viewer, operations.deposit(current.getId(), viewer.getUniqueId(), amount, economy),
                        "guild.deposited", Long.valueOf(amount), () -> refreshBank(viewer, guild.getId()));
                return;
            }
            openConfirm(viewer, current, GuildInventoryHolder.Confirm.WITHDRAW, null, amount,
                    "从公会银行取出到你的余额");
        });
    }

    private void requestChatMessage(final Player player, final GuildView guild, final boolean officers) {
        if (!features.isChatEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildGuiInput.Purpose purpose = officers ? GuildGuiInput.Purpose.OFFICER_CHAT_MESSAGE
                : GuildGuiInput.Purpose.CHAT_MESSAGE;
        input.request(player, purpose, guild.getId(), (viewer, session, text) -> {
            if (!recheckFeature(viewer, GuildFeatures.Feature.CHAT)) return;
            GuildView current = recheck(viewer, guild.getId(), null);
            if (current == null) return;
            GuildView.MemberView self = current.getMember(viewer.getUniqueId());
            if (self == null || (officers && self.getRoleLevel() < 1)) {
                messages.send(viewer, "error.no-permission");
                return;
            }
            chatRouter.send(viewer, text, officers);
            refreshChat(viewer, guild.getId());
        });
    }

    /**
     * Second validation pass for every guarded text session. The player may have
     * left, been kicked, lost the role or changed guild while the chat prompt was
     * open, so the submitted text is only applied against a re-read guild.
     */
    private GuildView recheck(Player viewer, long guildId, GuildPermissionKey permission) {
        GuildView current = safeOwnGuild(viewer);
        if (current == null || current.getId() != guildId) {
            messages.send(viewer, "error.no-permission");
            return null;
        }
        if (permission != null && !authorizer.require(viewer, current.getId(), permission, messages)) {
            return null;
        }
        return current;
    }

    /** Second pass for a member-scoped text session; the target must still be a member. */
    private GuildView recheckMember(Player viewer, long guildId, UUID targetId, GuildPermissionKey permission) {
        GuildView current = recheck(viewer, guildId, permission);
        if (current == null) return null;
        if (targetId == null || current.getMember(targetId) == null) {
            messages.send(viewer, "error.not-found");
            return null;
        }
        if (!targetId.equals(viewer.getUniqueId())
                && !authorizer.canManage(viewer, current.getId(), targetId)) {
            messages.send(viewer, "error.no-permission");
            return null;
        }
        return current;
    }

    /** Second pass for a feature switch that may have been turned off meanwhile. */
    private boolean recheckFeature(Player viewer, GuildFeatures.Feature feature) {
        if (features.isEnabled(feature)) return true;
        messages.send(viewer, "error.feature-disabled");
        return false;
    }

    private long parseAmount(Player player, String text) {
        try {
            long amount = Long.parseLong(text);
            if (amount <= 0L) throw new NumberFormatException();
            return amount;
        } catch (NumberFormatException invalid) {
            messages.send(player, "error.invalid-number");
            return -1L;
        }
    }

    // ---------------------------------------------------------------- actions

    private void requestGuildSearch(final Player player, final int returnPage) {
        input.request(player, GuildGuiInput.Purpose.BROWSE_SEARCH, 0L,
                (viewer, session, text) -> {
                    GuildView guild = service.findByName(text).orElse(null);
                    if (guild == null) {
                        messages.send(viewer, "error.not-found");
                        openBrowse(viewer, returnPage);
                        return;
                    }
                    openDetail(viewer, guild.getId(), returnPage);
                });
    }

    private void acceptInvitation(Player player) {
        RequestRegistry.PendingEntry invitation = safeInvitation(player);
        if (invitation == null) {
            messages.send(player, "error.not-found");
            return;
        }
        operations.acceptInvite(player.getUniqueId()).whenComplete((guild, failure) -> {
            if (!operations.isRunningOnPrimaryThread() || !player.isOnline()) return;
            if (failure != null) { requests.reportFailure(player, failure); return; }
            messages.send(player, "guild.joined", guild == null ? "" : guild.getName());
            openMain(player);
        });
    }

    private void declineInvitation(Player player) {
        try {
            service.declineInvite(player.getUniqueId());
            messages.send(player, "guild.invite-declined");
        } catch (GuildServiceException none) {
            messages.send(player, "error.not-found");
        }
        openRoot(player);
    }

    private void cancelJoinRequest(Player player) {
        try {
            service.cancelJoinRequest(player.getUniqueId());
            messages.send(player, "guild.request-cancelled");
            openRoot(player);
        } catch (GuildServiceException none) {
            messages.send(player, "error.not-found");
        }
    }

    private void confirmRoleChange(Player player, GuildView guild, UUID targetId, boolean promote) {
        GuildView.MemberView target = guild.getMember(targetId);
        if (target == null) { messages.send(player, "error.not-found"); return; }
        GuildRole current = GuildRole.valueOf(target.getRole());
        GuildRole next = adjacent(current, promote);
        if (next == null || !authorizer.canSetRole(player, guild.getId(), targetId, next)) {
            messages.send(player, "error.no-permission");
            return;
        }
        openConfirm(player, guild, promote ? GuildInventoryHolder.Confirm.PROMOTE
                : GuildInventoryHolder.Confirm.DEMOTE, targetId, 0L,
                current.name() + " -> " + next.name());
    }

    /** Refreshes whichever guild page is still open after a committed write. */
    private void refreshMain(Player player, long guildId) { refresh(player, guildId, GuildInventoryHolder.Action.MAIN); }

    private void refreshMembers(Player player, long guildId) {
        refresh(player, guildId, GuildInventoryHolder.Action.MEMBERS);
    }

    private void refreshSettings(Player player, long guildId) {
        refresh(player, guildId, GuildInventoryHolder.Action.SETTINGS);
    }

    private void refreshPermissions(Player player, long guildId) {
        refresh(player, guildId, GuildInventoryHolder.Action.PERMISSIONS);
    }

    private void refreshBank(Player player, long guildId) {
        refresh(player, guildId, GuildInventoryHolder.Action.BANK);
    }

    private void refreshChat(Player player, long guildId) {
        refresh(player, guildId, GuildInventoryHolder.Action.CHAT);
    }

    private void refreshMemberActions(Player player, long guildId, UUID targetId) {
        if (!isShowing(player, GuildInventoryHolder.Action.MEMBER_ACTIONS)) return;
        GuildView guild = safeFind(guildId);
        if (guild == null) { openMain(player); return; }
        openMemberActions(player, guild, targetId);
    }

    private void refreshTitleEditor(Player player, long guildId, UUID targetId) {
        if (!isShowing(player, GuildInventoryHolder.Action.TITLE_EDIT)
                && !isShowing(player, GuildInventoryHolder.Action.TITLE_COLOR)) {
            return;
        }
        GuildView guild = safeFind(guildId);
        if (guild == null) { openMain(player); return; }
        openTitleEditor(player, guild, targetId);
    }

    private void refresh(Player player, long guildId, GuildInventoryHolder.Action expected) {
        if (!player.isOnline() || !isShowing(player, expected)) return;
        GuildView guild = safeFind(guildId);
        if (guild == null) { openMain(player); return; }
        switch (expected) {
            case MAIN: openMain(player, guild); break;
            case MEMBERS: openMembers(player, guild, 0); break;
            case SETTINGS: openSettings(player, guild); break;
            case PERMISSIONS: openPermissions(player, guild); break;
            case BANK: openBank(player, guild); break;
            case CHAT: openChat(player, guild); break;
            default: break;
        }
    }

    private boolean isShowing(Player player, GuildInventoryHolder.Action action) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuildInventoryHolder)) return false;
        GuildInventoryHolder open = (GuildInventoryHolder) player.getOpenInventory().getTopInventory().getHolder();
        return open.getAction() == action && open.getViewerId().equals(player.getUniqueId());
    }

    /**
     * Runs one typed operation and reports its outcome on the primary thread,
     * then refreshes the panel only when the same page is still open.
     */
    private void run(Player player, CompletableFuture<?> future, String successKey, Object successArgument,
                     Runnable after) {
        future.whenComplete((ignored, failure) -> {
            if (!operations.isRunningOnPrimaryThread() || !player.isOnline()) return;
            if (failure != null) {
                requests.reportFailure(player, failure);
                return;
            }
            if (successKey != null) {
                if (successArgument == null) messages.send(player, successKey);
                else messages.send(player, successKey, successArgument);
            }
            if (after != null) after.run();
        });
    }

    // ---------------------------------------------------------------- helpers

    private Inventory create(GuildInventoryHolder holder, int size, String title) {
        Inventory inventory = Bukkit.createInventory(holder, size, GuildGuiIcons.color(title));
        holder.setInventory(inventory);
        return inventory;
    }

    private void decorate(Inventory inventory, int from, int to) {
        for (int slot = from; slot < to; slot++) {
            inventory.setItem(slot, GuildGuiIcons.filler());
        }
    }

    private void navigation(Inventory inventory, GuildInventoryHolder holder, int page, int pages, int total) {
        if (page > 0) {
            inventory.setItem(SLOT_PREV, GuildGuiIcons.button(Material.ARROW, "&e上一页", "&7第 " + page + " 页"));
        } else {
            inventory.setItem(SLOT_PREV, GuildGuiIcons.filler());
        }
        inventory.setItem(SLOT_PAGE, GuildGuiIcons.button(Material.PAPER,
                "&7第 &f" + (page + 1) + " &7/ &f" + Math.max(1, pages) + " &7页",
                "&7共 &f" + total + " &7项"));
        if (page + 1 < pages) {
            inventory.setItem(SLOT_NEXT, GuildGuiIcons.button(Material.ARROW, "&e下一页",
                    "&7第 " + (page + 2) + " 页"));
        } else {
            inventory.setItem(SLOT_NEXT, GuildGuiIcons.filler());
        }
        inventory.setItem(SLOT_BACK, GuildGuiIcons.button(Material.ARROW, "&e返回", "&7返回上一页"));
    }

    private boolean guardEnabled(Player player) {
        if (features.isGuiEnabled()) return true;
        messages.send(player, "error.feature-disabled");
        return false;
    }

    private GuildView ownGuild(Player player) {
        return safeOwnGuild(player);
    }

    private GuildView safeOwnGuild(Player player) {
        try {
            return service.findByMember(player.getUniqueId()).orElse(null);
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    /** Requires that the viewer still belongs to the guild the page was bound to. */
    private GuildView requireOwnGuild(Player player, long guildId) {
        GuildView guild = safeOwnGuild(player);
        if (guild == null) {
            player.closeInventory();
            messages.send(player, "error.no-guild");
            return null;
        }
        if (guild.getId() != guildId) {
            player.closeInventory();
            messages.send(player, "error.no-permission");
            return null;
        }
        return guild;
    }

    private GuildView safeFind(long guildId) {
        try {
            return service.findById(guildId).orElse(null);
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    private RequestRegistry.PendingEntry safeInvitation(Player player) {
        try {
            return service.pendingInvitation(player.getUniqueId());
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    private RequestRegistry.PendingEntry safeRequest(Player player) {
        try {
            return service.pendingRequest(player.getUniqueId());
        } catch (GuildServiceException unavailable) {
            return null;
        }
    }

    private PlayerSettings safeCachedSettings(Player player) {
        try {
            return operations.cachedPlayerSettings(player.getUniqueId());
        } catch (RuntimeException unavailable) {
            return new PlayerSettings(player.getUniqueId(), true, true);
        }
    }

    private int safeMemberLimit(GuildView guild) {
        try {
            return service.memberLimit(guild);
        } catch (GuildServiceException unavailable) {
            return 0;
        }
    }

    private boolean economyAvailable() {
        return economy != null && economy.isAvailable();
    }

    private String safeCurrencyName() {
        if (economy == null) return "";
        try {
            return economy.currencyName();
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private int pendingRequestCount(GuildView guild) {
        try {
            return service.joinRequests(guild.getId()).size();
        } catch (GuildServiceException unavailable) {
            return 0;
        }
    }

    private int onlineCount(GuildView guild) {
        int count = 0;
        for (GuildView.MemberView member : guild.getMembers()) {
            Player online = Bukkit.getPlayer(member.getPlayerId());
            if (online != null && online.isOnline()) count++;
        }
        return count;
    }

    private List<GuildView.MemberView> sortedMembers(GuildView guild) {
        List<GuildView.MemberView> members = new ArrayList<GuildView.MemberView>(guild.getMembers());
        Collections.sort(members, new Comparator<GuildView.MemberView>() {
            @Override public int compare(GuildView.MemberView first, GuildView.MemberView second) {
                int byRole = Integer.compare(second.getRoleLevel(), first.getRoleLevel());
                if (byRole != 0) return byRole;
                return first.getPlayerId().toString().compareTo(second.getPlayerId().toString());
            }
        });
        return members;
    }

    private String memberName(GuildView.MemberView member) {
        return features.isNicknameEnabled() ? member.getDisplayName(displayName(member.getPlayerId()))
                : displayName(member.getPlayerId());
    }

    private String displayName(UUID playerId) {
        if (playerId == null) return "";
        Player online = Bukkit.getPlayer(playerId);
        if (online != null) return online.getName();
        OfflinePlayer offline = Bukkit.getOfflinePlayer(playerId);
        String name = offline == null ? null : offline.getName();
        if (name != null && !name.isEmpty()) return name;
        String raw = playerId.toString();
        return raw.length() > 8 ? raw.substring(0, 8) : raw;
    }

    static GuildRole adjacent(GuildRole role, boolean up) {
        if (role == null) return null;
        if (up) {
            if (role == GuildRole.MEMBER) return GuildRole.ADMIN;
            if (role == GuildRole.ADMIN) return GuildRole.DEPUTY;
            return null;
        }
        if (role == GuildRole.DEPUTY) return GuildRole.ADMIN;
        if (role == GuildRole.ADMIN) return GuildRole.MEMBER;
        return null;
    }

    static GuildRole stepRole(GuildRole current, int direction) {
        int index = 0;
        if (current != null) {
            for (int position = 0; position < ROLE_CYCLE.length; position++) {
                if (ROLE_CYCLE[position] == current) {
                    index = position;
                    break;
                }
            }
        }
        int next = (index + direction) % ROLE_CYCLE.length;
        if (next < 0) next += ROLE_CYCLE.length;
        return ROLE_CYCLE[next];
    }

    static int pageCount(int total) {
        if (total <= 0) return 1;
        return (total + LIST_SLOTS - 1) / LIST_SLOTS;
    }

    private static int clampPage(int page, int pages) {
        if (page < 0) return 0;
        if (page >= pages) return Math.max(0, pages - 1);
        return page;
    }

    private static String onOff(boolean value) {
        return value ? "&a开启" : "&c关闭";
    }

    private static List<String> wrap(String text) {
        List<String> lines = new ArrayList<String>();
        if (text == null || text.isEmpty()) {
            lines.add("&7无");
            return lines;
        }
        String remaining = text;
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

    private static List<String> loreOrNone(List<String> values, String fallback) {
        List<String> lore = new ArrayList<String>();
        if (values == null || values.isEmpty()) {
            lore.add(fallback);
            return lore;
        }
        for (String value : values) {
            lore.add("&7- &f" + value);
        }
        return lore;
    }

    private static String formatDuration(long seconds) {
        if (seconds < 0L) return "-";
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long rest = seconds % 60L;
        if (hours > 0L) return hours + " 小时 " + minutes + " 分";
        if (minutes > 0L) return minutes + " 分 " + rest + " 秒";
        return rest + " 秒";
    }

    private static String formatInstant(long epochMillis) {
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.ROOT);
        return format.format(new java.util.Date(epochMillis));
    }

    private static String describe(GuildInventoryHolder.Confirm confirm) {
        switch (confirm) {
            case LEAVE: return "退出公会";
            case DISBAND: return "解散公会";
            case TRANSFER: return "转让会长";
            case KICK: return "踢出成员";
            case PROMOTE: return "提升职位";
            case DEMOTE: return "降低职位";
            case MUTE: return "禁言成员";
            case UNMUTE: return "解除禁言";
            case WITHDRAW: return "取出公会银行";
            case UPGRADE: return "公会升级";
            case SET_PUBLIC: return "切换公开状态";
            default: return "未知操作";
        }
    }
}
