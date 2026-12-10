package com.guild.bukkit.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Typed GUI context. No handler derives identity or action from an inventory title/item name. */
public final class GuildInventoryHolder implements InventoryHolder {
    public enum Action { MAIN, MANAGE, TITLE_EDIT, BANK }

    private final long guildId;
    private final Action action;
    private final UUID targetId;
    private final Map<Integer, UUID> membersBySlot = new HashMap<Integer, UUID>();
    private Inventory inventory;

    public GuildInventoryHolder(long guildId, Action action, UUID targetId) {
        this.guildId = guildId;
        this.action = action;
        this.targetId = targetId;
    }

    public long getGuildId() { return guildId; }
    public Action getAction() { return action; }
    public UUID getTargetId() { return targetId; }
    void setInventory(Inventory inventory) { this.inventory = inventory; }
    void setMember(int slot, UUID memberId) { membersBySlot.put(Integer.valueOf(slot), memberId); }
    UUID getMember(int slot) { return membersBySlot.get(Integer.valueOf(slot)); }

    @Override
    public Inventory getInventory() { return inventory; }
}
