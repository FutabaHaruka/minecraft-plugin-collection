package com.guild.persistence;

/** Signals that an administrator's confirmed change no longer matches committed data. */
public final class AdminPreconditionException extends RuntimeException {
    public enum Reason { MISSING, STALE }

    private final Reason reason;

    public AdminPreconditionException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }

    public static AdminPreconditionException missing(long guildId) {
        return new AdminPreconditionException(Reason.MISSING, "找不到公会 " + guildId + "。");
    }

    public static AdminPreconditionException stale(long guildId) {
        return new AdminPreconditionException(Reason.STALE, "公会 " + guildId + " 的数据已发生变化，请刷新后重试。");
    }
}
