package com.guild.bukkit.command;

import com.guild.bukkit.GuildAuthorizer;
import com.guild.bukkit.GuildFeatures;
import com.guild.bukkit.GuildChatRouter;
import com.guild.bukkit.GuildChatState;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.gui.GuildGuiController;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.EconomyGateway;
import com.guild.bukkit.service.GuildBuffService;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.RequestRegistry;
import com.guild.bukkit.service.GuildUpgradeRules;
import com.guild.bukkit.service.GuildView;
import com.guild.core.GuildPermissionKey;
import com.guild.core.GuildRole;
import com.guild.core.LegacyColorCodec;
import com.guild.core.MemberTitle;
import com.guild.persistence.IntegrityReport;
import com.guild.persistence.PlayerSettings;
import com.guild.bukkit.service.PlayerSettingsService;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Main /guild command surface. Every aggregate mutation is delegated to BukkitGuildService. */
public final class GuildCommand implements CommandExecutor, TabCompleter {
    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final GuildAuthorizer authorizer;
    private final MessageService messages;
    private final EconomyGateway economy;
    private final GuildUpgradeRules upgradeRules;
    private final GuildChatState chatState;
    private final GuildChatRouter chatRouter;
    private final GuildGuiController gui;
    private final GuildFeatures features;
    private final GuildBuffService buffs;
    private java.util.function.BiFunction<CommandSender, String[], Boolean> adminExtensions;

    public void setAdminExtensions(java.util.function.BiFunction<CommandSender, String[], Boolean> adminExtensions) {
        this.adminExtensions = adminExtensions;
    }

    public GuildCommand(BukkitGuildService service, AsyncGuildOperations operations, GuildAuthorizer authorizer,
                        MessageService messages, EconomyGateway economy, GuildUpgradeRules upgradeRules,
                        GuildChatState chatState, GuildChatRouter chatRouter, GuildGuiController gui, GuildFeatures features,
                        GuildBuffService buffs) {
        this.service = service;
        this.operations = operations;
        this.authorizer = authorizer;
        this.messages = messages;
        this.economy = economy;
        this.upgradeRules = upgradeRules;
        this.chatState = chatState;
        this.chatRouter = chatRouter;
        this.gui = gui;
        this.features = features;
        this.buffs = buffs;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            // Players land on the inventory panel; a console sender keeps the text help.
            if (sender instanceof Player) {
                gui.openMain((Player) sender);
            } else {
                help(sender);
            }
            return true;
        }
        if ("help".equalsIgnoreCase(args[0])) {
            help(sender);
            return true;
        }
        try {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if ("admin".equals(sub)) {
                return admin(sender, args);
            }
            Player player = requirePlayer(sender);
            if (player == null) {
                return true;
            }
            if ("create".equals(sub)) create(player, args);
            else if ("info".equals(sub)) info(player, args);
            else if ("list".equals(sub)) list(player);
            else if ("listguilds".equals(sub)) listGuilds(player);
            else if ("join".equals(sub)) join(player, args);
            else if ("request".equals(sub)) request(player, args);
            else if ("requests".equals(sub)) requests(player);
            else if ("invite".equals(sub)) invite(player, args);
            else if ("accept".equals(sub)) accept(player, args);
            else if ("decline".equals(sub)) decline(player);
            else if ("leave".equals(sub)) leave(player);
            else if ("kick".equals(sub)) kick(player, args);
            else if ("promote".equals(sub)) changeRole(player, args, true);
            else if ("demote".equals(sub)) changeRole(player, args, false);
            else if ("transfer".equals(sub)) transfer(player, args);
            else if ("disband".equals(sub)) disband(player);
            else if ("rename".equals(sub)) rename(player, args);
            else if ("tag".equals(sub)) tag(player, args);
            else if ("tagcolor".equals(sub)) tagColor(player, args);
            else if ("motd".equals(sub)) motd(player, args);
            else if ("chat".equals(sub)) chat(player, args, false);
            else if ("officerchat".equals(sub)) chat(player, args, true);
            else if ("balance".equals(sub)) balance(player);
            else if ("bank".equals(sub)) bank(player);
            else if ("deposit".equals(sub)) deposit(player, args);
            else if ("withdraw".equals(sub)) withdraw(player, args);
            else if ("upgrade".equals(sub)) upgrade(player);
            else if ("mute".equals(sub)) mute(player, args, true);
            else if ("unmute".equals(sub)) mute(player, args, false);
            else if ("permission".equals(sub)) permission(player, args);
            else if ("title".equals(sub)) title(player, args);
            else if ("member".equals(sub) && args.length > 1 && "title".equalsIgnoreCase(args[1])) title(player, slice(args, 1));
            else if ("member".equals(sub) && args.length > 1 && "nickname".equalsIgnoreCase(args[1])) nickname(player, args);
            else if ("settings".equals(sub)) settings(player, args);
            else if ("online".equals(sub)) online(player);
            else if ("top".equals(sub)) top(player);
            else if ("gui".equals(sub)) gui.openMain(player);
            else if ("activity".equals(sub)) gui.openActivity(player);
            else messages.send(player, "error.usage", "/guild help");
        } catch (GuildServiceException exception) {
            sender.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + exception.getMessage());
        } catch (IllegalArgumentException exception) {
            sender.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + exception.getMessage());
        } catch (Exception exception) {
            sender.sendMessage(messages.get("prefix") + messages.get("error.storage"));
        }
        return true;
    }

    private void help(CommandSender sender) {
        messages.send(sender, "help.header");
        messages.send(sender, "help.line");
        messages.send(sender, "help.line2");
        messages.send(sender, "help.line3");
        messages.send(sender, "help.line4");
    }

    private void create(Player player, String[] args) {
        if (!player.hasPermission("guild.create") && !player.hasPermission("guild.admin")) {
            messages.send(player, "error.no-permission");
            return;
        }
        if (args.length < 2) { usage(player, "/guild create <名称>"); return; }
        complete(player, operations.create(player.getUniqueId(), join(args, 1)), new Consumer<GuildView>() {
            @Override public void accept(GuildView guild) { messages.send(player, "guild.created", guild.getName()); }
        });
    }

    private void info(Player player, String[] args) {
        GuildView guild = args.length < 2 ? ownGuild(player) : findGuild(join(args, 1));
        if (guild == null) return;
        messages.send(player, "guild.info", guild.getName(), guild.getId(), guild.getLevel(), guild.getMemberCount(),
                features.isTagEnabled() ? guild.getTagLegacy() : "");
        if (features.isMotdEnabled()) messages.send(player, "guild.motd", guild.getMotd());
    }

    private void list(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        messages.send(player, "guild.list-header", guild.getName());
        for (GuildView.MemberView member : guild.getMembers()) {
            messages.send(player, "guild.member-line", features.isNicknameEnabled() ? member.getDisplayName(nameOf(member.getPlayerId())) : nameOf(member.getPlayerId()), member.getTitle(), member.getRole());
        }
    }

    private void listGuilds(Player player) {
        messages.send(player, "guild.listguilds-header");
        for (GuildView guild : service.listGuilds()) {
            messages.send(player, "guild.listguilds-line", guild.getName(), features.isTagEnabled() ? guild.getTagLegacy() : "", guild.getMemberCount());
        }
    }

    private void join(Player player, String[] args) {
        if (args.length < 2) { usage(player, "/guild join <公会>"); return; }
        GuildView guild = findGuild(join(args, 1));
        if (guild.isPublicGuild()) {
            complete(player, operations.join(player.getUniqueId(), guild.getId(), true), new Consumer<Void>() {
                @Override public void accept(Void ignored) { messages.send(player, "guild.joined", guild.getName()); }
            });
            return;
        }
        service.requestJoin(player.getUniqueId(), guild.getId());
        messages.send(player, "guild.request-sent", guild.getName());
        notifyRequestManagers(guild, player);
    }

    private void request(Player player, String[] args) {
        if (args.length == 2 && "cancel".equalsIgnoreCase(args[1])) {
            service.cancelJoinRequest(player.getUniqueId());
            messages.send(player, "guild.request-cancelled");
            return;
        }
        usage(player, "/guild request cancel");
    }

    private void requests(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        List<RequestRegistry.PendingEntry> pending = service.joinRequests(guild.getId());
        messages.send(player, "guild.requests-header", pending.size());
        for (RequestRegistry.PendingEntry request : pending) {
            messages.send(player, "guild.requests-line", nameOf(request.getPlayerId()));
        }
    }

    private void notifyRequestManagers(GuildView guild, Player applicant) {
        for (GuildView.MemberView member : guild.getMembers()) {
            Player online = Bukkit.getPlayer(member.getPlayerId());
            if (online != null && online.isOnline()
                    && authorizer.can(online, guild.getId(), GuildPermissionKey.INVITE)) {
                messages.send(online, "guild.request-received", applicant.getName(), guild.getName());
            }
        }
    }

    private void invite(final Player player, String[] args) {
        final GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        if (args.length != 2) { usage(player, "/guild invite <玩家>"); return; }
        final OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        complete(player, operations.acceptsGuildInvites(target.getUniqueId()), new Consumer<Boolean>() {
            @Override public void accept(Boolean acceptsInvites) {
                GuildView current = service.findByMember(player.getUniqueId()).orElse(null);
                if (current == null || current.getId() != guild.getId()) {
                    messages.send(player, "error.no-permission");
                    return;
                }
                if (!authorizer.require(player, current.getId(), GuildPermissionKey.INVITE, messages)) return;
                if (!acceptsInvites.booleanValue()) {
                    messages.send(player, "guild.invite-disabled", nameOf(target.getUniqueId()));
                    return;
                }
                service.invite(guild.getId(), target.getUniqueId());
                messages.send(player, "guild.invited", nameOf(target.getUniqueId()));
                Player online = Bukkit.getPlayer(target.getUniqueId());
                if (online != null) messages.send(online, "guild.invite-received", guild.getName());
            }
        });
    }

    private void accept(final Player player, String[] args) {
        if (args.length == 1) {
            complete(player, operations.acceptInvite(player.getUniqueId()), new Consumer<GuildView>() {
                @Override public void accept(GuildView guild) { messages.send(player, "guild.joined", guild.getName()); }
            });
            return;
        }
        if (args.length != 2) { usage(player, "/guild accept [玩家]"); return; }
        final GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.INVITE, messages)) return;
        final OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        complete(player, operations.acceptJoinRequest(guild.getId(), target.getUniqueId()), new Consumer<GuildView>() {
            @Override public void accept(GuildView acceptedGuild) {
                messages.send(player, "guild.request-accepted", nameOf(target.getUniqueId()));
                Player online = Bukkit.getPlayer(target.getUniqueId());
                if (online != null && online.isOnline()) messages.send(online, "guild.joined", acceptedGuild.getName());
            }
        });
    }

    private void decline(Player player) {
        try {
            service.declineInvite(player.getUniqueId());
            messages.send(player, "guild.invite-declined");
        } catch (GuildServiceException noInvite) {
            service.cancelJoinRequest(player.getUniqueId());
            messages.send(player, "guild.request-cancelled");
        }
    }

    private void leave(Player player) {
        complete(player, operations.leave(player.getUniqueId()), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.left"); }
        });
    }

    private void kick(Player player, String[] args) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        if (args.length != 2) { usage(player, "/guild kick <玩家>"); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        if (!authorizer.canKick(player, guild.getId(), target.getUniqueId())) { messages.send(player, "error.no-permission"); return; }
        final java.util.UUID targetId = target.getUniqueId();
        complete(player, operations.kick(guild.getId(), targetId), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.kicked", nameOf(targetId)); }
        });
    }

    private void changeRole(Player player, String[] args, boolean promote) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        if (args.length != 2) { usage(player, "/guild " + (promote ? "promote" : "demote") + " <玩家>"); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        GuildRole current = service.getMemberRole(guild.getId(), target.getUniqueId());
        GuildRole next = adjacent(current, promote);
        if (next == null || !authorizer.canSetRole(player, guild.getId(), target.getUniqueId(), next)) {
            messages.send(player, "error.no-permission"); return;
        }
        final java.util.UUID targetId = target.getUniqueId();
        complete(player, operations.changeRole(guild.getId(), targetId, next), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.role-changed", nameOf(targetId)); }
        });
    }

    private void transfer(Player player, String[] args) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        if (args.length != 2) { usage(player, "/guild transfer <玩家>"); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        final java.util.UUID targetId = target.getUniqueId();
        complete(player, operations.transferOwnership(guild.getId(), targetId), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.transferred", nameOf(targetId)); }
        });
    }

    private void disband(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        complete(player, operations.disband(guild.getId()), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.disbanded"); }
        });
    }

    private void rename(Player player, String[] args) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.RENAME, messages)) return;
        if (args.length < 2) { usage(player, "/guild rename <名称>"); return; }
        final String name = join(args, 1);
        complete(player, operations.rename(guild.getId(), name), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.renamed", name); }
        });
    }

    private void tag(Player player, String[] args) {
        if (!features.isTagEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
        if (args.length < 2) { usage(player, "/guild tag <标签>"); return; }
        complete(player, operations.setTag(guild.getId(), join(args, 1)), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.tag-set"); }
        });
    }

    /** Only the 16 legacy color codes or "clear" are accepted; clear restores inline tag formatting. */
    private void tagColor(Player player, String[] args) {
        if (!features.isTagEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.TAG_EDIT, messages)) return;
        if (args.length != 2) { usage(player, "/guild tagcolor <&0-&f|clear>"); return; }
        String input = args[1].trim();
        if ("clear".equalsIgnoreCase(input)) {
            complete(player, operations.setTagColor(guild.getId(), ""), new Consumer<Void>() {
                @Override public void accept(Void ignored) { messages.send(player, "guild.tagcolor-cleared"); }
            });
            return;
        }
        if (input.length() == 3 && input.charAt(0) == LegacyColorCodec.SECTION_MARKER) {
            input = LegacyColorCodec.LEGACY_MARKER + input.substring(1);
        }
        if (!LegacyColorCodec.isSingleColor(input)) {
            messages.send(player, "guild.tagcolor-invalid");
            return;
        }
        final String color = input.toLowerCase(Locale.ROOT);
        complete(player, operations.setTagColor(guild.getId(), color), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.tagcolor-set", color); }
        });
    }

    private void motd(Player player, String[] args) {
        if (!features.isMotdEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        if (args.length < 2) { usage(player, "/guild motd <公告>"); return; }
        complete(player, operations.setMotd(guild.getId(), join(args, 1)), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.motd-set"); }
        });
    }

    private void chat(Player player, String[] args, boolean officersOnly) {
        if (!features.isChatEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        if (args.length > 1) {
            if (officersOnly && (ownGuild(player) == null || service.getMemberRole(ownGuild(player).getId(), player.getUniqueId()).getRank() < 1)) {
                messages.send(player, "error.no-permission"); return;
            }
            chatRouter.send(player, join(args, 1), officersOnly);
            return;
        }
        boolean enabled = officersOnly ? chatState.toggleOfficer(player.getUniqueId()) : chatState.toggleGuild(player.getUniqueId());
        messages.send(player, enabled ? (officersOnly ? "guild.officerchat-on" : "guild.chat-on") :
                (officersOnly ? "guild.officerchat-off" : "guild.chat-off"));
    }

    private void balance(Player player) {
        if (!features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild != null) messages.send(player, "guild.bank", guild.getBankBalance(), economy.currencyName());
    }

    private void bank(Player player) {
        if (!features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        gui.openBank(player);
    }

    private void deposit(Player player, String[] args) {
        if (!features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        long amount = amount(player, args, "/guild deposit <金额>");
        if (amount < 1L) return;
        if (!economy.isAvailable()) { messages.send(player, "error.economy-unavailable"); return; }
        complete(player, operations.deposit(guild.getId(), player.getUniqueId(), amount, economy),
                balance -> messages.send(player, "guild.deposited", amount));
    }

    private void withdraw(Player player, String[] args) {
        if (!features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        long amount = amount(player, args, "/guild withdraw <金额>");
        if (amount < 1L) return;
        if (!economy.isAvailable()) { messages.send(player, "error.economy-unavailable"); return; }
        complete(player, operations.withdraw(guild.getId(), player.getUniqueId(), amount, economy),
                balance -> messages.send(player, "guild.withdrawn", amount));
    }

    private void upgrade(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        complete(player, operations.upgrade(guild.getId(), player.getUniqueId(), upgradeRules, economy),
                upgraded -> messages.send(player, "guild.upgraded"));
    }

    private void mute(Player player, String[] args, boolean muted) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.MEMBER_MANAGE, messages)) return;
        if (args.length != 2) { usage(player, "/guild " + (muted ? "mute" : "unmute") + " <玩家>"); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        if (!authorizer.canManage(player, guild.getId(), target.getUniqueId())) { messages.send(player, "error.no-permission"); return; }
        complete(player, operations.setMuted(guild.getId(), target.getUniqueId(), muted), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.muted"); }
        });
    }

    private void permission(Player player, String[] args) {
        GuildView guild = ownGuild(player);
        if (guild == null || !authorizer.require(player, guild.getId(), GuildPermissionKey.ADMIN, messages)) return;
        if (args.length != 3) { usage(player, "/guild permission <rename|tag_edit|title_edit|title_color|member_manage|invite|kick|admin> <角色>"); return; }
        GuildPermissionKey key = GuildPermissionKey.valueOf(args[1].replace('-', '_').toUpperCase(Locale.ROOT));
        GuildRole role = GuildRole.valueOf(args[2].toUpperCase(Locale.ROOT));
        complete(player, operations.setPermissionMinimumRole(guild.getId(), key, role), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.permission-set"); }
        });
    }

    private void title(Player player, String[] args) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        if (args.length < 2) { usage(player, "/guild title <set|clear|default|color> ..."); return; }
        String action = args[1].toLowerCase(Locale.ROOT);
        if ("set".equals(action)) {
            if (args.length < 4) { usage(player, "/guild title set <玩家> <称号>"); return; }
            OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
            if (!canEditTitle(player, guild, target.getUniqueId())) return;
            String raw = join(args, 3);
            LegacyColorCodec.normalize(raw);
            if (raw.indexOf('&') >= 0 && !authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_COLOR, messages)) return;
            complete(player, operations.setTitleText(guild.getId(), target.getUniqueId(), raw), new Consumer<Void>() {
                @Override public void accept(Void ignored) { messages.send(player, "guild.title-set"); }
            });
        } else if ("clear".equals(action) || "default".equals(action)) {
            UUIDTarget target = args.length >= 3 ? target(args[2]) : new UUIDTarget(player.getUniqueId(), player.getName());
            if (!canEditTitle(player, guild, target.id)) return;
            complete(player, operations.setTitle(guild.getId(), target.id, MemberTitle.clear()), new Consumer<Void>() {
                @Override public void accept(Void ignored) { messages.send(player, "guild.title-set"); }
            });
        } else if ("color".equals(action)) {
            if (args.length != 4) { usage(player, "/guild title color <玩家> <颜色代码>"); return; }
            OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
            if (!canEditTitle(player, guild, target.getUniqueId()) || !authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_COLOR, messages)) return;
            MemberTitle.of(null, args[3]);
            complete(player, operations.setTitleFormatting(guild.getId(), target.getUniqueId(), args[3]), new Consumer<Void>() {
                @Override public void accept(Void ignored) { messages.send(player, "guild.title-set"); }
            });
        } else {
            usage(player, "/guild title <set|clear|default|color> ...");
        }
    }

    private void nickname(final Player player, String[] args) {
        if (!features.isNicknameEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        final GuildView guild = ownGuild(player);
        if (guild == null) return;
        if (args.length < 4) { usage(player, "/guild member nickname <玩家> <昵称|clear>"); return; }
        final OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
        if (!canEditTitle(player, guild, target.getUniqueId())) return;
        final String raw = join(args, 3);
        final String nickname = "clear".equalsIgnoreCase(raw) ? null : raw;
        complete(player, operations.setNickname(guild.getId(), target.getUniqueId(), nickname), new Consumer<Void>() {
            @Override public void accept(Void ignored) { messages.send(player, "guild.nickname-set", nameOf(target.getUniqueId())); }
        });
    }

    private void settings(final Player player, String[] args) {
        if (args.length != 2) { usage(player, "/guild settings <invites|notify>"); return; }
        final PlayerSettingsService.Preference preference;
        if ("invites".equalsIgnoreCase(args[1])) {
            preference = PlayerSettingsService.Preference.INVITES;
        } else if ("notify".equalsIgnoreCase(args[1])) {
            if (!features.isNotificationEnabled()) { messages.send(player, "error.feature-disabled"); return; }
            preference = PlayerSettingsService.Preference.JOIN_NOTIFICATIONS;
        } else {
            usage(player, "/guild settings <invites|notify>");
            return;
        }
        complete(player, operations.togglePlayerSetting(player.getUniqueId(), preference), new Consumer<PlayerSettings>() {
            @Override public void accept(PlayerSettings settings) {
                boolean enabled = preference == PlayerSettingsService.Preference.INVITES
                        ? settings.isGuildInvites() : settings.isJoinNotifications();
                messages.send(player, "guild.setting-toggled", preference == PlayerSettingsService.Preference.INVITES ? "邀请" : "上下线通知",
                        enabled ? "开启" : "关闭");
            }
        });
    }

    private void online(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        List<String> names = new ArrayList<String>();
        for (GuildView.MemberView member : guild.getMembers()) {
            Player online = Bukkit.getPlayer(member.getPlayerId());
            if (online != null && online.isOnline()) {
                names.add(features.isNicknameEnabled() ? member.getDisplayName(online.getName()) : online.getName());
            }
        }
        messages.send(player, "guild.online", names.size(), joinNames(names));
    }

    private void top(Player player) {
        GuildView guild = ownGuild(player);
        if (guild == null) return;
        List<GuildView.MemberView> ranked = new ArrayList<GuildView.MemberView>(guild.getMembers());
        Collections.sort(ranked, new java.util.Comparator<GuildView.MemberView>() {
            @Override public int compare(GuildView.MemberView first, GuildView.MemberView second) {
                int byContribution = Long.compare(second.getDailyContribution(), first.getDailyContribution());
                return byContribution != 0 ? byContribution : first.getPlayerId().toString().compareTo(second.getPlayerId().toString());
            }
        });
        messages.send(player, "guild.top-header");
        int limit = Math.min(10, ranked.size());
        for (int index = 0; index < limit; index++) {
            GuildView.MemberView member = ranked.get(index);
            messages.send(player, "guild.top-line", index + 1,
                    features.isNicknameEnabled() ? member.getDisplayName(nameOf(member.getPlayerId())) : nameOf(member.getPlayerId()), member.getDailyContribution());
        }
    }

    private boolean canEditTitle(Player player, GuildView guild, java.util.UUID target) {
        if (!authorizer.require(player, guild.getId(), GuildPermissionKey.TITLE_EDIT, messages)) return false;
        if (!target.equals(player.getUniqueId()) && !authorizer.canManage(player, guild.getId(), target)) {
            messages.send(player, "error.no-permission");
            return false;
        }
        return true;
    }

    private boolean admin(final CommandSender sender, String[] args) {
        if (adminExtensions != null && adminExtensions.apply(sender, args)) return true;
        if (!sender.hasPermission("guild.admin")) { messages.send(sender, "error.no-permission"); return true; }
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        if ("status".equals(action)) {
            messages.send(sender, "admin.status", "memory", service.listGuilds().size(), economy.isAvailable());
        } else if ("list".equals(action)) {
            List<GuildView> guilds = service.listGuilds();
            messages.send(sender, "admin.list-header", guilds.size());
            for (GuildView guild : guilds) {
                messages.send(sender, "admin.list-line", guild.getId(), guild.getName(), guild.getMemberCount(), guild.getLevel());
            }
        } else if ("info".equals(action)) {
            if (args.length < 3) { usage(sender, "/guild admin info <公会ID|名称>"); return true; }
            GuildView guild = adminGuild(join(args, 2));
            messages.send(sender, "admin.info", guild.getId(), guild.getName(), guild.getOwnerId(), guild.getLevel(),
                    guild.getMemberCount(), guild.getBankBalance(), guild.getExperience());
            sender.sendMessage("公会修订号 " + service.getGuildRevision(guild.getId()));
        } else if ("members".equals(action)) {
            if (args.length < 3) { usage(sender, "/guild admin members <公会ID|名称>"); return true; }
            GuildView guild = adminGuild(join(args, 2));
            messages.send(sender, "admin.members-header", guild.getName(), guild.getMemberCount());
            for (GuildView.MemberView member : guild.getMembers()) {
                messages.send(sender, "admin.members-line", member.getPlayerId(), member.getDisplayName(nameOf(member.getPlayerId())),
                        member.getRole(), member.getDailyContribution());
            }
        } else if ("player".equals(action)) {
            if (args.length != 3) { usage(sender, "/guild admin player <玩家>"); return true; }
            OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
            GuildView guild = service.findByMember(target.getUniqueId()).orElse(null);
            if (guild == null) {
                messages.send(sender, "admin.player-none", nameOf(target.getUniqueId()), target.getUniqueId());
            } else {
                GuildView.MemberView member = guild.getMember(target.getUniqueId());
                messages.send(sender, "admin.player", nameOf(target.getUniqueId()), target.getUniqueId(), guild.getId(), guild.getName(),
                        member == null ? "" : member.getRole());
            }
        } else if ("buff".equals(action)) {
            if (args.length != 3) { usage(sender, "/guild admin buff <reload|status>"); return true; }
            if ("reload".equalsIgnoreCase(args[2])) {
                reloadBuffs(sender);
            } else if ("status".equalsIgnoreCase(args[2])) {
                buffStatus(sender);
            } else {
                usage(sender, "/guild admin buff <reload|status>");
            }
        } else if ("flush".equals(action)) {
            completeSender(sender, operations.flushStorage(), ignored -> sender.sendMessage("SodaGuild 已刷新存储。"));
        } else if ("dbcheck".equals(action) || "repair".equals(action)) {
            final boolean repairRequested = "repair".equals(action);
            completeSender(sender, operations.inspectDatabase(), new Consumer<IntegrityReport>() {
                @Override public void accept(IntegrityReport report) {
                    messages.send(sender, repairRequested ? "admin.repair-report" : "admin.dbcheck", report.isHealthy(),
                            report.getGuildCount(), report.getMemberCount(), report.getBankCount(), report.getViolations().size());
                    for (String violation : report.getViolations()) {
                        messages.send(sender, "admin.dbcheck-violation", violation);
                    }
                }
            });
        } else {
            usage(sender, "/sodaguild admin <gui|status|flush|buff|dbcheck|list|info|members|player|repair|storage|activity|level|experience|delete>");
        }
        return true;
    }

    /** Prints the live buff diagnostics; the service reports its own state, nothing is assumed. */
    private void buffStatus(CommandSender sender) {
        if (buffs == null) {
            messages.send(sender, "admin.buff-unavailable");
            return;
        }
        messages.send(sender, "admin.buff-status-header");
        sender.sendMessage(buffs.diagnostics());
    }

    /** Asynchronous buff.yml reload; every outcome is reported on the primary thread. */
    private void reloadBuffs(final CommandSender sender) {
        if (buffs == null) {
            messages.send(sender, "admin.buff-reload-failed", "BUFF 服务未启用");
            return;
        }
        buffs.reloadAsync(new GuildBuffService.ReloadListener() {
            @Override public void onReloadResult(GuildBuffService.ReloadOutcome outcome, String detail) {
                // The callback fires later on the primary thread, so the permission is checked
                // again before anything is printed to the sender.
                if (!sender.hasPermission("guild.admin")) {
                    messages.send(sender, "error.no-permission");
                    return;
                }
                switch (outcome) {
                    case SUCCESS:
                        messages.send(sender, "admin.buff-reload-success");
                        // The applied configuration alone never proves the optional integration is
                        // active, so the real state follows the success line.
                        sender.sendMessage(buffs.diagnostics());
                        break;
                    case BUSY:
                        messages.send(sender, "admin.buff-reload-busy");
                        break;
                    case UNAVAILABLE:
                        messages.send(sender, "admin.buff-reload-failed", detail == null ? "" : detail);
                        break;
                    default:
                        messages.send(sender, "admin.buff-reload-failed", detail == null ? "" : detail);
                        break;
                }
            }
        });
    }

    private GuildView adminGuild(String identifier) {
        try {
            long id = Long.parseLong(identifier);
            GuildView byId = service.findById(id).orElse(null);
            if (byId != null) return byId;
        } catch (NumberFormatException ignored) {
            // A non-numeric identifier is a guild name.
        }
        GuildView byName = service.findByName(identifier).orElse(null);
        if (byName == null) throw new GuildServiceException("找不到该公会。");
        return byName;
    }

    private GuildView ownGuild(Player player) {
        GuildView guild = service.findByMember(player.getUniqueId()).orElse(null);
        if (guild == null) messages.send(player, "error.no-guild");
        return guild;
    }

    private GuildView findGuild(String name) {
        GuildView guild = service.findByName(name).orElse(null);
        if (guild == null) throw new GuildServiceException("找不到该公会。");
        return guild;
    }

    private Player requirePlayer(CommandSender sender) {
        if (!(sender instanceof Player)) {
            messages.send(sender, "error.players-only");
            return null;
        }
        return (Player) sender;
    }

    private long amount(Player player, String[] args, String syntax) {
        if (args.length != 2) { usage(player, syntax); return -1L; }
        try {
            long amount = Long.parseLong(args[1]);
            if (amount <= 0L) throw new NumberFormatException();
            return amount;
        } catch (NumberFormatException exception) {
            messages.send(player, "error.invalid-number");
            return -1L;
        }
    }

    private <T> void complete(Player player, CompletableFuture<T> future, Consumer<T> success) {
        completeSender(player, future, success);
    }

    private <T> void completeSender(CommandSender sender, CompletableFuture<T> future, Consumer<T> success) {
        future.whenComplete((result, failure) -> {
            if (!operations.isRunningOnPrimaryThread() || (sender instanceof Player && !((Player) sender).isOnline())) {
                return;
            }
            if (failure == null) {
                try {
                    success.accept(result);
                    return;
                } catch (RuntimeException callbackFailure) {
                    failure = callbackFailure;
                }
            }
            while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) {
                failure = failure.getCause();
            }
            if (failure instanceof GuildServiceException || failure instanceof IllegalArgumentException) {
                sender.sendMessage(messages.get("prefix") + org.bukkit.ChatColor.RED + failure.getMessage());
            } else {
                messages.send(sender, "error.storage");
            }
        });
    }

    private void usage(CommandSender sender, String syntax) { messages.send(sender, "error.usage", syntax); }
    private String nameOf(java.util.UUID playerId) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(playerId);
        return player.getName() == null ? playerId.toString() : player.getName();
    }
    private UUIDTarget target(String name) { OfflinePlayer player = Bukkit.getOfflinePlayer(name); return new UUIDTarget(player.getUniqueId(), nameOf(player.getUniqueId())); }
    private static String joinNames(List<String> names) {
        if (names.isEmpty()) return "无";
        StringBuilder joined = new StringBuilder();
        for (int index = 0; index < names.size(); index++) {
            if (index > 0) joined.append(", ");
            joined.append(names.get(index));
        }
        return joined.toString();
    }
    private static String join(String[] args, int start) { StringBuilder text = new StringBuilder(); for (int index = start; index < args.length; index++) { if (index > start) text.append(' '); text.append(args[index]); } return text.toString(); }
    private static String[] slice(String[] args, int start) { return Arrays.copyOfRange(args, start, args.length); }
    private static GuildRole adjacent(GuildRole role, boolean up) {
        if (up) { if (role == GuildRole.MEMBER) return GuildRole.ADMIN; if (role == GuildRole.ADMIN) return GuildRole.DEPUTY; }
        else { if (role == GuildRole.DEPUTY) return GuildRole.ADMIN; if (role == GuildRole.ADMIN) return GuildRole.MEMBER; }
        return null;
    }

    private static final class UUIDTarget {
        private final java.util.UUID id;
        @SuppressWarnings("unused") private final String name;
        private UUIDTarget(java.util.UUID id, String name) { this.id = id; this.name = name; }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return prefix(args[0], Arrays.asList("help", "create", "info", "list", "listguilds", "join", "request", "requests", "invite", "accept", "decline", "leave", "kick", "promote", "demote", "transfer", "disband", "rename", "tag", "tagcolor", "motd", "chat", "officerchat", "balance", "bank", "deposit", "withdraw", "upgrade", "mute", "unmute", "permission", "member", "title", "settings", "online", "top", "gui", "activity", "admin"));
        if (args.length == 2 && "request".equalsIgnoreCase(args[0])) return prefix(args[1], Arrays.asList("cancel"));
        if (args.length == 2 && "tagcolor".equalsIgnoreCase(args[0])) {
            List<String> colors = new ArrayList<String>();
            colors.add("clear");
            for (int index = 0; index < LegacyColorCodec.COLORS.length(); index++) {
                colors.add("&" + LegacyColorCodec.COLORS.charAt(index));
            }
            return prefix(args[1], colors);
        }
        if (args.length == 2 && "title".equalsIgnoreCase(args[0])) return prefix(args[1], Arrays.asList("set", "clear", "default", "color"));
        if (args.length == 2 && "member".equalsIgnoreCase(args[0])) return prefix(args[1], Arrays.asList("title", "nickname"));
        if (args.length == 2 && "settings".equalsIgnoreCase(args[0])) return prefix(args[1], Arrays.asList("invites", "notify"));
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0])) return prefix(args[1], Arrays.asList("gui", "status", "flush", "buff", "dbcheck", "list", "info", "members", "player", "repair", "storage", "activity", "level", "experience", "delete"));
        if (args.length == 3 && "admin".equalsIgnoreCase(args[0]) && "buff".equalsIgnoreCase(args[1])) return prefix(args[2], Arrays.asList("reload", "status"));
        return Collections.emptyList();
    }

    private List<String> prefix(String partial, List<String> options) {
        List<String> result = new ArrayList<String>();
        for (String option : options) if (option.startsWith(partial.toLowerCase(Locale.ROOT))) result.add(option);
        return result;
    }
}
