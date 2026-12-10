package com.guild.bukkit.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Typed player-GUI context. No handler derives identity, page or action from an
 * inventory title or item name; every click is resolved through this holder.
 *
 * <p>One holder instance describes exactly one open inventory: the viewer, the
 * guild the page is bound to (0 for guild-independent pages), the page, the
 * current pagination offset, an optional member target and an optional pending
 * in-session confirmation. Slot maps keep list pages addressable without
 * encoding IDs into item lore.</p>
 */
public final class GuildInventoryHolder implements InventoryHolder {
    /** Player-panel pages. */
    public enum Action {
        /** Guild-independent root: create/browse/settings when the viewer has no guild. */
        ROOT,
        /** Pending invitation accept/decline page. */
        INVITATION,
        /** Own-guild root menu. */
        MAIN,
        /** Paginated public guild browser. */
        BROWSE,
        /** Detail page of one guild (own or browsed). */
        DETAIL,
        /** Paginated own-guild member list. */
        MEMBERS,
        /** Actions for one selected member. */
        MEMBER_ACTIONS,
        /** Paginated online-member list. */
        ONLINE,
        /** Today's contribution ranking. */
        TOP,
        /** Paginated pending join requests. */
        REQUESTS,
        /** Accept or decline one selected join request. */
        REQUEST_ACTIONS,
        /** Guild profile settings: rename, tag, tag color, motd. */
        SETTINGS,
        /** Tag color picker. */
        TAG_COLOR,
        /** Delegated role-permission editor. */
        PERMISSIONS,
        /** Title editor for one member. */
        TITLE_EDIT,
        /** Title color picker for one member. */
        TITLE_COLOR,
        /** Bank balance and deposit/withdraw entry points. */
        BANK,
        /** Upgrade cost preview and confirmation. */
        UPGRADE,
        /** Guild online-reward page. */
        ACTIVITY,
        /** Guild/officer chat channel toggles and message entry. */
        CHAT,
        /** Personal preference toggles. */
        PERSONAL,
        /** In-session confirmation page for one pending operation. */
        CONFIRM,
        /** Help / command reference page reachable from the panel. */
        HELP
    }

    /** Operations that require an explicit in-panel confirmation. */
    public enum Confirm {
        NONE,
        LEAVE,
        DISBAND,
        TRANSFER,
        KICK,
        PROMOTE,
        DEMOTE,
        MUTE,
        UNMUTE,
        WITHDRAW,
        UPGRADE,
        SET_PUBLIC
    }

    private final UUID viewerId;
    private final long guildId;
    private final Action action;
    private final int page;
    private final UUID targetId;
    private final Confirm confirm;
    private final long amount;
    private final String detail;
    private final Map<Integer, UUID> membersBySlot = new HashMap<Integer, UUID>();
    private final Map<Integer, Long> guildsBySlot = new HashMap<Integer, Long>();
    private final Map<Integer, String> valuesBySlot = new HashMap<Integer, String>();
    private Inventory inventory;

    public GuildInventoryHolder(UUID viewerId, long guildId, Action action) {
        this(viewerId, guildId, action, 0, null, Confirm.NONE, 0L, null);
    }

    public GuildInventoryHolder(UUID viewerId, long guildId, Action action, int page) {
        this(viewerId, guildId, action, page, null, Confirm.NONE, 0L, null);
    }

    public GuildInventoryHolder(UUID viewerId, long guildId, Action action, int page, UUID targetId,
                                Confirm confirm, long amount, String detail) {
        if (viewerId == null) {
            throw new NullPointerException("viewerId");
        }
        if (action == null) {
            throw new NullPointerException("action");
        }
        this.viewerId = viewerId;
        this.guildId = guildId;
        this.action = action;
        this.page = page < 0 ? 0 : page;
        this.targetId = targetId;
        this.confirm = confirm == null ? Confirm.NONE : confirm;
        this.amount = amount;
        this.detail = detail;
    }

    public UUID getViewerId() { return viewerId; }
    public long getGuildId() { return guildId; }
    public Action getAction() { return action; }
    public int getPage() { return page; }
    public UUID getTargetId() { return targetId; }
    public Confirm getConfirm() { return confirm; }
    public long getAmount() { return amount; }
    public String getDetail() { return detail; }

    void setInventory(Inventory inventory) { this.inventory = inventory; }

    void setMember(int slot, UUID memberId) { membersBySlot.put(Integer.valueOf(slot), memberId); }
    UUID getMember(int slot) { return membersBySlot.get(Integer.valueOf(slot)); }

    void setGuild(int slot, long id) { guildsBySlot.put(Integer.valueOf(slot), Long.valueOf(id)); }
    Long getGuild(int slot) { return guildsBySlot.get(Integer.valueOf(slot)); }

    void setValue(int slot, String value) { valuesBySlot.put(Integer.valueOf(slot), value); }
    String getValue(int slot) { return valuesBySlot.get(Integer.valueOf(slot)); }

    @Override
    public Inventory getInventory() { return inventory; }
}
