package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Safe fallback repository used until a persistence adapter is supplied. */
public final class InMemoryGuildRepository implements GuildRepository {
    private final Map<GuildId, Guild> guilds = new LinkedHashMap<GuildId, Guild>();
    private long nextId = 1L;
    private boolean open;

    @Override
    public void open() {
        open = true;
    }

    @Override
    public List<Guild> loadAll() {
        requireOpen();
        List<Guild> copies = new ArrayList<Guild>(guilds.size());
        for (Guild guild : guilds.values()) {
            copies.add(guild.copy());
        }
        return copies;
    }

    @Override
    public Guild create(Guild guild) {
        requireOpen();
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        for (Guild existing : guilds.values()) {
            if (existing.getName().getNormalized().equals(guild.getName().getNormalized())) {
                throw new IllegalArgumentException("Guild name already exists: " + guild.getName().getNormalized());
            }
        }
        Guild stored = copyWithId(guild, new GuildId(nextId++));
        guilds.put(stored.getId(), stored);
        return stored.copy();
    }

    @Override
    public void save(Guild guild) {
        requireOpen();
        if (guild == null) {
            throw new NullPointerException("guild");
        }
        Guild changed = guild.copy();
        Guild stored = guilds.get(guild.getId());
        if (stored != null && changed.getBankBalance() != stored.getBankBalance()) {
            changed.setBankBalance(stored.getBankBalance());
        }
        guilds.put(guild.getId(), changed);
    }

    @Override
    public void rename(GuildId guildId, GuildName name) {
        requireOpen();
        Guild stored = guilds.get(guildId);
        if (stored == null) {
            throw new IllegalArgumentException("Unknown guild: " + guildId);
        }
        for (Map.Entry<GuildId, Guild> entry : guilds.entrySet()) {
            if (!entry.getKey().equals(guildId) && entry.getValue().getName().getNormalized().equals(name.getNormalized())) {
                throw new IllegalArgumentException("Guild name already exists: " + name.getNormalized());
            }
        }
        stored.rename(name);
    }

    @Override
    public void delete(GuildId guildId) {
        requireOpen();
        guilds.remove(guildId);
    }

    @Override
    public long applyBankChange(GuildId guildId, long amount, java.util.UUID actorId, String reason) {
        requireOpen();
        Guild guild = guilds.get(guildId);
        if (guild == null) {
            throw new IllegalArgumentException("Unknown guild: " + guildId);
        }
        Guild changed = guild.copy();
        if (amount >= 0L) {
            changed.deposit(amount);
        } else if (!changed.withdraw(-amount)) {
            throw new IllegalArgumentException("Bank balance would be invalid");
        }
        guilds.put(guildId, changed);
        return changed.getBankBalance();
    }

    @Override
    public Guild addExperience(GuildId guildId, java.util.Map<java.util.UUID, Long> contributions) {
        requireOpen();
        if (contributions == null || contributions.isEmpty()) {
            throw new IllegalArgumentException("contributions must not be empty");
        }
        Guild current = guilds.get(guildId);
        if (current == null) {
            throw new IllegalArgumentException("Unknown guild: " + guildId);
        }
        Guild changed = current.copy();
        long total = 0L;
        for (java.util.Map.Entry<java.util.UUID, Long> entry : contributions.entrySet()) {
            Long amount = entry.getValue();
            if (entry.getKey() == null || amount == null || amount.longValue() <= 0L) {
                throw new IllegalArgumentException("contributions must contain positive UUID amounts");
            }
            total = Math.addExact(total, amount.longValue());
        }
        changed.addExperience(total);
        changed.addDailyExperience(total);
        for (java.util.Map.Entry<java.util.UUID, Long> entry : contributions.entrySet()) {
            // A player can leave after earning experience and before the batch commits.
            // The guild still keeps the experience, while the removed member has no row to update.
            if (changed.hasMember(entry.getKey())) {
                changed.addMemberContribution(entry.getKey(), entry.getValue().longValue());
                changed.addMemberDailyContribution(entry.getKey(), entry.getValue().longValue());
            }
        }
        guilds.put(guildId, changed);
        return changed.copy();
    }

    @Override
    public void flush() {
        requireOpen();
    }

    @Override
    public void close() {
        open = false;
    }

    private Guild copyWithId(Guild source, GuildId id) {
        return new Guild(id, source.getName(), source.getOwnerId(), source.getTag(), source.getTagColor(), source.getLevel(),
                source.getExperience(), source.getDailyExperience(), source.getMotd(), source.isPublicGuild(),
                source.getBankBalance(), source.getCreatedAt(), source.getUpdatedAt(), source.getPermissions(),
                source.getMemberList());
    }

    private void requireOpen() {
        if (!open) {
            throw new IllegalStateException("Guild repository is not open");
        }
    }
}
