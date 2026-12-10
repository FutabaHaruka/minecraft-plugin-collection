package com.guild.persistence;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Read-only structural integrity result; no repair is attempted. */
public final class IntegrityReport {
    private final long guildCount;
    private final long memberCount;
    private final long bankCount;
    private final List<String> violations;

    public IntegrityReport(long guildCount, long memberCount, long bankCount, List<String> violations) {
        this.guildCount = guildCount; this.memberCount = memberCount; this.bankCount = bankCount;
        this.violations = Collections.unmodifiableList(new ArrayList<String>(violations));
    }
    public long getGuildCount() { return guildCount; }
    public long getMemberCount() { return memberCount; }
    public long getBankCount() { return bankCount; }
    public boolean isHealthy() { return violations.isEmpty(); }
    public List<String> getViolations() { return violations; }
}
