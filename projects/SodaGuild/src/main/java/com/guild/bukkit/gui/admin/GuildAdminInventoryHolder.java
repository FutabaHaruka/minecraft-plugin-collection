package com.guild.bukkit.gui.admin;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Typed server-admin panel context.
 *
 * <p>No admin handler derives the viewer, the target guild, the page or the pending
 * action from an inventory title, an item name or lore. Each open inventory owns one
 * holder instance, and slot maps address list rows so no identifier is ever encoded
 * into presentation. The type is separate from the player panel's
 * {@code GuildInventoryHolder} on purpose: neither controller can capture the other's
 * clicks.</p>
 *
 * <p>{@code version} is the {@code updated_at} value a page was rendered with. It
 * travels with the page so a submit can prove that nothing was committed in between,
 * instead of overwriting a newer change. {@code subject} carries the one selected
 * non-guild value a page needs, such as a snapshot file name.</p>
 */
public final class GuildAdminInventoryHolder implements InventoryHolder {
    /** Admin panel pages. */
    public enum Page {
        /** Paginated server-wide guild list, including non-public guilds. */
        LIST,
        /** Everything stored for one guild. */
        DETAIL,
        /** Paginated member list of one guild. */
        MEMBERS,
        /** Server-level audited actions for one member of the selected guild. */
        MEMBER,
        /** Level/experience edit preview. */
        LEVEL,
        /** Name, tag, tag color, announcement and visibility of the selected guild. */
        PROFILE,
        /** In-session confirmation page for one pending destructive change. */
        CONFIRM,
        /** Server state, storage flush, snapshot entry point and buff reload. */
        STATUS,
        /** Read-only database integrity report. */
        INTEGRITY,
        /** Reward reconciliation items awaiting or needing manual review. */
        RECONCILE,
        /** Snapshot list with export/list actions. */
        STORAGE,
        /** Preview of one selected snapshot file. */
        SNAPSHOT
    }

    /** Operations that must be confirmed on their own page before they run. */
    public enum Confirm {
        NONE,
        LEVEL,
        DELETE,
        TRANSFER,
        IMPORT
    }

    private final UUID viewerId;
    private final Page page;
    private final long guildId;
    private final int index;
    private final String query;
    private final Confirm confirm;
    private final Integer pendingLevel;
    private final Long pendingExperience;
    private final UUID targetId;
    private final long version;
    private final String subject;
    private final String expectedDigest;
    private final Map<Integer, Long> guildsBySlot = new HashMap<Integer, Long>();
    private final Map<Integer, UUID> membersBySlot = new HashMap<Integer, UUID>();
    private final Map<Integer, String> valuesBySlot = new HashMap<Integer, String>();
    private Inventory inventory;

    public GuildAdminInventoryHolder(UUID viewerId, Page page, long guildId, int index, String query,
                                     Confirm confirm, Integer pendingLevel, Long pendingExperience,
                                     UUID targetId, long version, String subject, String expectedDigest) {
        if (viewerId == null) throw new NullPointerException("viewerId");
        if (page == null) throw new NullPointerException("page");
        this.viewerId = viewerId;
        this.page = page;
        this.guildId = guildId;
        this.index = index < 0 ? 0 : index;
        this.query = query == null ? "" : query;
        this.confirm = confirm == null ? Confirm.NONE : confirm;
        this.pendingLevel = pendingLevel;
        this.pendingExperience = pendingExperience;
        this.targetId = targetId;
        this.version = version;
        this.subject = subject == null ? "" : subject;
        this.expectedDigest = expectedDigest == null ? "" : expectedDigest;
    }

    private GuildAdminInventoryHolder(GuildAdminInventoryHolder copy, String newSubject, String newDigest) {
        this(copy.viewerId, copy.page, copy.guildId, copy.index, copy.query, copy.confirm, copy.pendingLevel,
                copy.pendingExperience, copy.targetId, copy.version, newSubject, newDigest);
    }

    /** Copy constructor used by the page helpers; the preview digest is empty unless one was set. */
    private GuildAdminInventoryHolder(UUID viewerId, Page page, long guildId, int index, String query,
                                      Confirm confirm, Integer pendingLevel, Long pendingExperience,
                                      UUID targetId, long version, String subject) {
        this(viewerId, page, guildId, index, query, confirm, pendingLevel, pendingExperience, targetId, version,
                subject, "");
    }

    /** Guild-independent page. */
    public static GuildAdminInventoryHolder root(UUID viewerId, Page page) {
        return new GuildAdminInventoryHolder(viewerId, page, 0L, 0, null, Confirm.NONE, null, null, null, 0L, null);
    }

    /** Paginated guild list bound to one search term. */
    public static GuildAdminInventoryHolder list(UUID viewerId, String query, int index) {
        return new GuildAdminInventoryHolder(viewerId, Page.LIST, 0L, index, query, Confirm.NONE, null, null, null,
                0L, null);
    }

    /** Page for one guild. */
    public static GuildAdminInventoryHolder guild(UUID viewerId, Page page, long guildId) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, 0, null, Confirm.NONE, null, null, null, 0L,
                null);
    }

    /** Page for one guild and one member, bound to the version it was rendered with. */
    public static GuildAdminInventoryHolder member(UUID viewerId, long guildId, UUID targetId, long version) {
        return new GuildAdminInventoryHolder(viewerId, Page.MEMBER, guildId, 0, null, Confirm.NONE, null, null,
                targetId, version, null);
    }

    /** Confirmation page for one guild, bound to the version it was rendered with. */
    public static GuildAdminInventoryHolder confirming(UUID viewerId, long guildId, Confirm confirm,
                                                       Integer pendingLevel, Long pendingExperience, long version) {
        return new GuildAdminInventoryHolder(viewerId, Page.CONFIRM, guildId, 0, null, confirm,
                pendingLevel, pendingExperience, null, version, null);
    }

    /** Confirmation page for one member action, keeping the target and the page version. */
    public static GuildAdminInventoryHolder confirmingMember(UUID viewerId, long guildId, UUID targetId,
                                                             Confirm confirm, long version) {
        return new GuildAdminInventoryHolder(viewerId, Page.CONFIRM, guildId, 0, null, confirm, null, null,
                targetId, version, null);
    }

    /** Confirmation page for importing one snapshot file. */
    public static GuildAdminInventoryHolder confirmingImport(UUID viewerId, String fileName) {
        return new GuildAdminInventoryHolder(viewerId, Page.CONFIRM, 0L, 0, null, Confirm.IMPORT, null, null,
                null, 0L, fileName);
    }

    /** Snapshot preview page for one file. */
    public static GuildAdminInventoryHolder snapshot(UUID viewerId, String fileName, int index) {
        return new GuildAdminInventoryHolder(viewerId, Page.SNAPSHOT, 0L, index, null, Confirm.NONE, null, null,
                null, 0L, fileName);
    }

    public GuildAdminInventoryHolder atIndex(int newIndex) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, newIndex, query, confirm,
                pendingLevel, pendingExperience, targetId, version, subject);
    }

    public GuildAdminInventoryHolder withQuery(String newQuery) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, 0, newQuery, confirm,
                pendingLevel, pendingExperience, targetId, version, subject);
    }

    public GuildAdminInventoryHolder withVersion(long newVersion) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, index, query, confirm,
                pendingLevel, pendingExperience, targetId, newVersion, subject);
    }

    /** Same page, same guild, new unconfirmed level/experience candidates. */
    public GuildAdminInventoryHolder withPending(Integer level, Long experience) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, index, query, confirm, level, experience,
                targetId, version, subject);
    }

    public UUID getViewerId() { return viewerId; }
    public Page getPage() { return page; }
    public long getGuildId() { return guildId; }
    public int getIndex() { return index; }
    public String getQuery() { return query; }
    public Confirm getConfirm() { return confirm; }
    public Integer getPendingLevel() { return pendingLevel; }
    public Long getPendingExperience() { return pendingExperience; }
    public UUID getTargetId() { return targetId; }

    /** The {@code updated_at} value this page was rendered with, or 0 when not applicable. */
    public long getVersion() { return version; }

    /** The one selected non-guild value this page needs, such as a snapshot file name. */
    public String getSubject() { return subject; }

    /** The snapshot digest this page was previewed with, empty when not applicable. */
    public String getExpectedDigest() { return expectedDigest; }

    /** Copy of this holder carrying the preview digest an import must still match. */
    public GuildAdminInventoryHolder withExpectedDigest(String newExpectedDigest) {
        return new GuildAdminInventoryHolder(viewerId, page, guildId, index, query, confirm,
                pendingLevel, pendingExperience, targetId, version, subject,
                newExpectedDigest == null ? "" : newExpectedDigest);
    }

    void setInventory(Inventory inventory) { this.inventory = inventory; }

    void setGuild(int slot, long guildId) { guildsBySlot.put(Integer.valueOf(slot), Long.valueOf(guildId)); }
    Long getGuild(int slot) { return guildsBySlot.get(Integer.valueOf(slot)); }

    void setMember(int slot, UUID memberId) { membersBySlot.put(Integer.valueOf(slot), memberId); }
    UUID getMember(int slot) { return membersBySlot.get(Integer.valueOf(slot)); }

    void setValue(int slot, String value) { valuesBySlot.put(Integer.valueOf(slot), value); }
    String getValue(int slot) { return valuesBySlot.get(Integer.valueOf(slot)); }

    @Override
    public Inventory getInventory() { return inventory; }
}
