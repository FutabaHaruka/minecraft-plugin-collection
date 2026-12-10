package com.guild.persistence;

import java.util.UUID;

/**
 * One immutable administrative audit row.
 *
 * <p>The {@code auditKey} is the stable identity used by snapshots and cross-database export;
 * the auto-increment column only orders rows inside one database. Free-text values (old/new
 * MOTD, names) are bounded here so a single row can never exceed its declared column width.</p>
 */
public final class AdminAuditEntry {
    public static final int MAX_TEXT = 512;

    private final String auditKey;
    private final long createdAt;
    private final UUID actorId;
    private final String actorName;
    private final AdminAction action;
    private final long guildId;
    private final String guildName;
    private final UUID targetId;
    private final String targetName;
    private final String fieldKey;
    private final String oldValue;
    private final String newValue;
    private final String reason;
    private final AuditResult result;
    private final String detail;

    private AdminAuditEntry(Builder builder) {
        this.auditKey = builder.auditKey == null ? UUID.randomUUID().toString() : builder.auditKey;
        this.createdAt = builder.createdAt > 0L ? builder.createdAt : System.currentTimeMillis();
        this.actorId = builder.actorId;
        this.actorName = bound(builder.actorName, 64);
        this.action = builder.action;
        this.guildId = builder.guildId;
        this.guildName = bound(builder.guildName, 128);
        this.targetId = builder.targetId;
        this.targetName = bound(builder.targetName, 64);
        this.fieldKey = bound(builder.fieldKey, 64);
        this.oldValue = bound(builder.oldValue, MAX_TEXT);
        this.newValue = bound(builder.newValue, MAX_TEXT);
        this.reason = bound(builder.reason, MAX_TEXT);
        this.result = builder.result == null ? AuditResult.SUCCESS : builder.result;
        this.detail = bound(builder.detail, 1024);
    }

    public static Builder builder(AdminAction action, long guildId) {
        if (action == null) {
            throw new NullPointerException("action");
        }
        return new Builder(action, guildId);
    }

    /** Rehydrates a stored row without re-validating or re-truncating it. */
    static AdminAuditEntry stored(String auditKey, long createdAt, UUID actorId, String actorName, AdminAction action,
                                  long guildId, String guildName, UUID targetId, String targetName, String fieldKey,
                                  String oldValue, String newValue, String reason, AuditResult result, String detail) {
        Builder builder = new Builder(action, guildId);
        builder.auditKey = auditKey;
        builder.createdAt = createdAt;
        builder.actorId = actorId;
        builder.actorName = actorName;
        builder.guildName = guildName;
        builder.targetId = targetId;
        builder.targetName = targetName;
        builder.fieldKey = fieldKey;
        builder.oldValue = oldValue;
        builder.newValue = newValue;
        builder.reason = reason;
        builder.result = result;
        builder.detail = detail;
        return new AdminAuditEntry(builder);
    }

    public String getAuditKey() { return auditKey; }
    public long getCreatedAt() { return createdAt; }
    public UUID getActorId() { return actorId; }
    public String getActorName() { return actorName; }
    public AdminAction getAction() { return action; }
    public long getGuildId() { return guildId; }
    public String getGuildName() { return guildName; }
    public UUID getTargetId() { return targetId; }
    public String getTargetName() { return targetName; }
    public String getFieldKey() { return fieldKey; }
    public String getOldValue() { return oldValue; }
    public String getNewValue() { return newValue; }
    public String getReason() { return reason; }
    public AuditResult getResult() { return result; }
    public String getDetail() { return detail; }

    public AdminAuditEntry withResult(AuditResult newResult, String newDetail) {
        Builder builder = new Builder(action, guildId);
        builder.auditKey = auditKey;
        builder.createdAt = createdAt;
        builder.actorId = actorId;
        builder.actorName = actorName;
        builder.guildName = guildName;
        builder.targetId = targetId;
        builder.targetName = targetName;
        builder.fieldKey = fieldKey;
        builder.oldValue = oldValue;
        builder.newValue = newValue;
        builder.reason = reason;
        builder.result = newResult;
        builder.detail = newDetail;
        return new AdminAuditEntry(builder);
    }

    private static String bound(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    public static final class Builder {
        private final AdminAction action;
        private final long guildId;
        private String auditKey;
        private long createdAt;
        private UUID actorId;
        private String actorName;
        private String guildName;
        private UUID targetId;
        private String targetName;
        private String fieldKey;
        private String oldValue;
        private String newValue;
        private String reason;
        private AuditResult result = AuditResult.SUCCESS;
        private String detail;

        private Builder(AdminAction action, long guildId) {
            this.action = action;
            this.guildId = guildId;
        }

        public Builder actor(UUID id, String name) { this.actorId = id; this.actorName = name; return this; }
        public Builder guildName(String name) { this.guildName = name; return this; }
        public Builder target(UUID id, String name) { this.targetId = id; this.targetName = name; return this; }
        public Builder field(String key, Object oldValue, Object newValue) {
            this.fieldKey = key;
            this.oldValue = oldValue == null ? "" : String.valueOf(oldValue);
            this.newValue = newValue == null ? "" : String.valueOf(newValue);
            return this;
        }
        public Builder reason(String value) { this.reason = value; return this; }
        public Builder result(AuditResult value) { this.result = value; return this; }
        public Builder detail(String value) { this.detail = value; return this; }
        public AdminAuditEntry build() { return new AdminAuditEntry(this); }
    }
}
