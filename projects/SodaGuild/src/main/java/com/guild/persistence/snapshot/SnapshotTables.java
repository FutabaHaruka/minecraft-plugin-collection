package com.guild.persistence.snapshot;

import com.guild.persistence.ActivityRewardState;
import com.guild.persistence.ActivitySchema;
import com.guild.persistence.AdminSchema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The allowlisted set of tables a snapshot may contain.
 *
 * <p>Only the tables registered here are exported or imported. Everything else in the
 * database (schema history, legacy v3 tables, migration maps) is deliberately excluded,
 * and a file naming an unregistered table is rejected before any row is touched.
 *
 * <p>Table and column names come from the owning module's schema constants rather than
 * from string literals here, so a rename in {@link ActivitySchema} or {@link AdminSchema}
 * breaks this file at compile time instead of silently dropping rows from a snapshot.
 *
 * <p>The list is ordered so that parent rows are inserted before the rows that reference
 * them, which keeps a plain sequential load valid even on backends whose foreign keys
 * cannot be deferred.
 */
public final class SnapshotTables {
    public static final String GUILDS = "guilds";
    public static final String PLAYER_SETTINGS = "player_settings";
    public static final String GUILD_MEMBERS = "guild_members";
    public static final String GUILD_PERMISSIONS = "guild_permissions";
    public static final String GUILD_BANKS = "guild_banks";
    public static final String GUILD_BANK_LEDGER = "guild_bank_ledger";

    public static final String GUILD_ACTIVITY_PROGRESS = ActivitySchema.TABLE_PROGRESS;
    public static final String GUILD_ACTIVITY_SETTLEMENTS = ActivitySchema.TABLE_SETTLEMENTS;
    public static final String GUILD_ACTIVITY_REWARD_ITEMS = ActivitySchema.TABLE_REWARD_ITEMS;

    public static final String GUILD_ADMIN_AUDIT = AdminSchema.TABLE_AUDIT;
    public static final String GUILD_DELETION_SNAPSHOTS = AdminSchema.TABLE_DELETIONS;

    /** Reward state column carrying the external-action reconciliation status. */
    public static final String REWARD_STATE_COLUMN = "state";

    private final List<SnapshotTable> tables;

    public SnapshotTables(List<SnapshotTable> tables) {
        if (tables == null) {
            throw new NullPointerException("tables");
        }
        Map<String, SnapshotTable> unique = new LinkedHashMap<String, SnapshotTable>();
        for (SnapshotTable table : tables) {
            if (table == null) {
                throw new NullPointerException("tables contains null");
            }
            if (unique.put(table.getName(), table) != null) {
                throw new IllegalArgumentException("Duplicate snapshot table registration: " + table.getName());
            }
        }
        this.tables = Collections.unmodifiableList(new ArrayList<SnapshotTable>(unique.values()));
    }

    /**
     * The tables SodaGuild owns, in load order.
     *
     * <p>The activity and admin tables are optional at runtime: a database that never
     * settled a reward or ran an admin write has no such table, and the exporter then
     * records the table as skipped instead of failing.
     */
    public static SnapshotTables standard() {
        return new SnapshotTables(Arrays.asList(
                SnapshotTable.of(GUILDS, "guild_id"),
                SnapshotTable.of(PLAYER_SETTINGS, "player_uuid"),
                SnapshotTable.of(GUILD_MEMBERS, "guild_id", "player_uuid"),
                SnapshotTable.of(GUILD_PERMISSIONS, "guild_id", "permission_key"),
                SnapshotTable.of(GUILD_BANKS, "guild_id"),
                SnapshotTable.of(GUILD_BANK_LEDGER, "entry_id"),
                SnapshotTable.of(GUILD_ACTIVITY_PROGRESS, "player_uuid", "activity_date"),
                SnapshotTable.of(GUILD_ACTIVITY_SETTLEMENTS, "player_uuid", "activity_date", "tier_index"),
                rewardItems(),
                SnapshotTable.of(GUILD_ADMIN_AUDIT, "audit_key"),
                SnapshotTable.of(GUILD_DELETION_SNAPSHOTS, "snapshot_key")));
    }

    /**
     * Reward items, with the one import transformation the plan requires.
     *
     * <p>A snapshot can capture an item whose external action was already in flight. Loading
     * it as {@code IN_PROGRESS} would leave a row that an operator could mistake for
     * completed work, and replaying it could grant the reward twice. On import such an item
     * becomes {@code UNCERTAIN}, which the reward state machine never dispatches
     * automatically; an unrecognised label degrades the same way. Nothing is executed: only
     * the stored label changes, and every change is reported.
     */
    private static SnapshotTable rewardItems() {
        Map<String, String> transitions = new LinkedHashMap<String, String>();
        transitions.put(ActivityRewardState.IN_PROGRESS.name(), ActivityRewardState.UNCERTAIN.name());
        List<String> passThrough = Arrays.asList(
                ActivityRewardState.PENDING.name(),
                ActivityRewardState.SUCCEEDED.name(),
                ActivityRewardState.FAILED.name(),
                ActivityRewardState.UNCERTAIN.name());
        return SnapshotTable.of(GUILD_ACTIVITY_REWARD_ITEMS, "record_id")
                .rule(ImportColumnRule.states(REWARD_STATE_COLUMN, passThrough, transitions,
                        ActivityRewardState.UNCERTAIN.name()));
    }

    /** Returns a new registration set with the given tables added at the end. */
    public SnapshotTables with(SnapshotTable... additional) {
        List<SnapshotTable> merged = new ArrayList<SnapshotTable>(tables);
        merged.addAll(Arrays.asList(additional));
        return new SnapshotTables(merged);
    }

    /** Returns the registered table, or null when the name is not allowlisted. */
    public SnapshotTable find(String name) {
        for (SnapshotTable table : tables) {
            if (table.getName().equals(name)) {
                return table;
            }
        }
        return null;
    }

    public List<SnapshotTable> asList() { return tables; }

    public List<String> names() {
        List<String> names = new ArrayList<String>(tables.size());
        for (SnapshotTable table : tables) {
            names.add(table.getName());
        }
        return names;
    }
}
