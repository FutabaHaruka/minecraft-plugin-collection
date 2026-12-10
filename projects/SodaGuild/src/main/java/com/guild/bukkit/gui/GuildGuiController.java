package com.guild.bukkit.gui;

import com.guild.bukkit.GuildAuthorizer;
import com.guild.bukkit.GuildFeatures;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.GuildView;
import com.guild.core.GuildPermissionKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

/** Small 1.12-compatible GUI backed exclusively by typed holder context. */
public final class GuildGuiController implements Listener {
    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final GuildAuthorizer authorizer;
    private final MessageService messages;
    private final GuildFeatures features;

    public GuildGuiController(BukkitGuildService service, AsyncGuildOperations operations, GuildAuthorizer authorizer,
                              MessageService messages, GuildFeatures features) {
        this.service = service;
        this.operations = operations;
        this.authorizer = authorizer;
        this.messages = messages;
        this.features = features;
    }

    public void openMain(Player player) {
        if (!features.isGuiEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = service.findByMember(player.getUniqueId()).orElse(null);
        if (guild == null) { messages.send(player, "error.no-guild"); return; }
        GuildInventoryHolder holder = new GuildInventoryHolder(guild.getId(), GuildInventoryHolder.Action.MAIN, player.getUniqueId());
        Inventory inventory = inventory(holder, 27, messages.get("gui.title"));
        inventory.setItem(11, item(Material.BOOK, "&e" + guild.getName(), "&7等级: " + guild.getLevel(), "&7成员: " + guild.getMemberCount()));
        inventory.setItem(13, item(Material.NAME_TAG, "&b我的称号", "&7点击管理个人称号"));
        if (authorizer.can(player, guild.getId(), GuildPermissionKey.MEMBER_MANAGE)) {
            inventory.setItem(15, item(Material.REDSTONE_COMPARATOR, "&c公会管理", "&7成员与称号管理"));
        }
        if (features.isBankEnabled()) {
            inventory.setItem(17, item(Material.GOLD_INGOT, "&6公会银行", "&7余额: " + guild.getBankBalance(), "&7点击查看存入/取出命令"));
        }
        player.openInventory(inventory);
    }

    private void openManage(Player player, long guildId) {
        GuildView guild = service.findById(guildId).orElse(null);
        if (guild == null) { messages.send(player, "error.not-found"); return; }
        GuildInventoryHolder holder = new GuildInventoryHolder(guildId, GuildInventoryHolder.Action.MANAGE, null);
        Inventory inventory = inventory(holder, 27, messages.get("gui.manage-title"));
        int slot = 0;
        for (GuildView.MemberView member : guild.getMembers()) {
            if (slot >= 18) break;
            String displayName = features.isNicknameEnabled() ? member.getDisplayName(playerName(member.getPlayerId()))
                    : playerName(member.getPlayerId());
            holder.setMember(slot, member.getPlayerId());
            inventory.setItem(slot++, item(Material.SKULL_ITEM, "&f" + displayName,
                    "&7" + member.getTitle(), "&7点击编辑该成员称号"));
        }
        inventory.setItem(26, item(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    /** Opens a typed bank view; money movement stays in the existing typed commands. */
    public void openBank(Player player) {
        if (!features.isGuiEnabled() || !features.isBankEnabled()) { messages.send(player, "error.feature-disabled"); return; }
        GuildView guild = service.findByMember(player.getUniqueId()).orElse(null);
        if (guild == null) { messages.send(player, "error.no-guild"); return; }
        GuildInventoryHolder holder = new GuildInventoryHolder(guild.getId(), GuildInventoryHolder.Action.BANK, player.getUniqueId());
        Inventory inventory = inventory(holder, 27, messages.get("gui.bank-title"));
        inventory.setItem(11, item(Material.GOLD_INGOT, "&6公会银行余额", "&f" + guild.getBankBalance()));
        inventory.setItem(13, item(Material.EMERALD, "&a存入", "&7使用 /guild deposit <金额>", "&7由 Vault 从你的余额扣除后存入银行"));
        if (authorizer.can(player, guild.getId(), GuildPermissionKey.ADMIN)) {
            inventory.setItem(15, item(Material.REDSTONE, "&c取出", "&7使用 /guild withdraw <金额>", "&7仅有银行管理权限的成员可取出"));
        } else {
            inventory.setItem(15, item(Material.BARRIER, "&8取出", "&7需要公会管理权限", "&7使用 /guild withdraw <金额>"));
        }
        inventory.setItem(26, item(Material.ARROW, "&e返回", "&7返回公会面板"));
        player.openInventory(inventory);
    }

    private void openTitleEditor(Player player, long guildId, UUID targetId) {
        GuildView guild = service.findById(guildId).orElse(null);
        if (guild == null || guild.getMember(targetId) == null) { messages.send(player, "error.not-found"); return; }
        GuildInventoryHolder holder = new GuildInventoryHolder(guildId, GuildInventoryHolder.Action.TITLE_EDIT, targetId);
        Inventory inventory = inventory(holder, 27, messages.get("gui.title-editor"));
        inventory.setItem(11, item(Material.PAPER, "&e清除自定义称号", "&7恢复默认职位称号"));
        inventory.setItem(13, item(Material.NAME_TAG, "&b当前称号", "&7" + guild.getMember(targetId).getTitle()));
        inventory.setItem(15, item(Material.SIGN, "&a设置文字称号", "&7使用 /guild title set " + playerName(targetId) + " <称号>"));
        inventory.setItem(26, item(Material.ARROW, "&e返回", "&7返回管理面板"));
        player.openInventory(inventory);
        messages.send(player, "gui.title-hint");
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player) || !(event.getView().getTopInventory().getHolder() instanceof GuildInventoryHolder)) return;
        event.setCancelled(true);
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) return;
        Player player = (Player) event.getWhoClicked();
        GuildInventoryHolder holder = (GuildInventoryHolder) event.getView().getTopInventory().getHolder();
        try {
            GuildView current = service.findByMember(player.getUniqueId()).orElse(null);
            if (current == null || current.getId() != holder.getGuildId()) {
                player.closeInventory();
                messages.send(player, "error.no-permission");
                return;
            }
            switch (holder.getAction()) {
                case MAIN: clickMain(player, holder, event.getRawSlot()); break;
                case MANAGE: clickManage(player, holder, event.getRawSlot()); break;
                case TITLE_EDIT: clickTitleEditor(player, holder, event.getRawSlot()); break;
                case BANK: clickBank(player, holder, event.getRawSlot()); break;
                default: break;
            }
        } catch (GuildServiceException exception) {
            player.closeInventory();
            player.sendMessage(messages.get("prefix") + " &c" + exception.getMessage());
        }
    }

    private void clickMain(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == 13) {
            openTitleEditor(player, holder.getGuildId(), player.getUniqueId());
        } else if (slot == 17) {
            openBank(player);
        } else if (slot == 15) {
            if (authorizer.require(player, holder.getGuildId(), GuildPermissionKey.MEMBER_MANAGE, messages)) openManage(player, holder.getGuildId());
        }
    }

    private void clickManage(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == 26) { openMain(player); return; }
        UUID target = holder.getMember(slot);
        if (target == null || !authorizer.require(player, holder.getGuildId(), GuildPermissionKey.TITLE_EDIT, messages)) return;
        if (!target.equals(player.getUniqueId()) && !authorizer.canManage(player, holder.getGuildId(), target)) {
            messages.send(player, "error.no-permission"); return;
        }
        openTitleEditor(player, holder.getGuildId(), target);
    }

    private void clickBank(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == 26) {
            openMain(player);
            return;
        }
        if (slot == 13) {
            messages.send(player, "gui.bank-deposit-hint");
        } else if (slot == 15) {
            if (authorizer.can(player, holder.getGuildId(), GuildPermissionKey.ADMIN)) {
                messages.send(player, "gui.bank-withdraw-hint");
            } else {
                messages.send(player, "error.no-permission");
            }
        }
    }

    private void clickTitleEditor(Player player, GuildInventoryHolder holder, int slot) {
        if (slot == 26) { openManage(player, holder.getGuildId()); return; }
        if (slot != 11) return;
        UUID target = holder.getTargetId();
        if (!authorizer.require(player, holder.getGuildId(), GuildPermissionKey.TITLE_EDIT, messages)) return;
        if (!target.equals(player.getUniqueId()) && !authorizer.canManage(player, holder.getGuildId(), target)) {
            messages.send(player, "error.no-permission"); return;
        }
        operations.setTitle(holder.getGuildId(), target, com.guild.core.MemberTitle.clear()).whenComplete((ignored, failure) -> {
            if (!operations.isRunningOnPrimaryThread() || !player.isOnline()) return;
            if (failure != null) {
                messages.send(player, "error.storage");
                return;
            }
            messages.send(player, "guild.title-set");
            if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
                openTitleEditor(player, holder.getGuildId(), target);
            }
        });
    }

    private Inventory inventory(GuildInventoryHolder holder, int size, String title) {
        Inventory inventory = Bukkit.createInventory(holder, size, title);
        holder.setInventory(inventory);
        return inventory;
    }

    private String playerName(UUID playerId) {
        String name = Bukkit.getOfflinePlayer(playerId).getName();
        return name == null ? playerId.toString() : name;
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(org.bukkit.ChatColor.translateAlternateColorCodes('&', name));
        if (lore.length > 0) {
            java.util.List<String> translated = new java.util.ArrayList<String>();
            for (String line : lore) translated.add(org.bukkit.ChatColor.translateAlternateColorCodes('&', line));
            meta.setLore(translated);
        }
        stack.setItemMeta(meta);
        return stack;
    }
}
