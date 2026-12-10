package com.guild.bukkit.service;

import com.guild.core.Guild;
import com.guild.core.GuildId;
import com.guild.core.GuildName;
import com.guild.core.MemberTitle;
import org.junit.Test;

import java.util.Collections;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class GuildValidationPolicyTest {
    @Test
    public void colorCodesDoNotCountTowardConfiguredLimits() {
        BukkitGuildService service = started(new GuildValidationPolicy(3, 3, 2, 2));
        UUID owner = UUID.randomUUID();

        GuildView guild = service.create(owner, "&a猫😀A");
        service.setTag(guild.getId(), "&b😀A");
        service.setTitleText(guild.getId(), owner, "&c😀A");

        assertEquals("猫😀A", guild.getNamePlain());
        assertEquals("&b😀A", service.findById(guild.getId()).get().getTag());
        assertEquals("😀A", service.findById(guild.getId()).get().getMember(owner).getTitlePlain());
    }

    @Test
    public void createAndRenameApplyTheSameConfiguredNameRange() {
        final BukkitGuildService service = started(new GuildValidationPolicy(3, 4, 16, 4));
        final UUID owner = UUID.randomUUID();

        expectValidation(new Runnable() {
            @Override public void run() { service.create(owner, "&a猫😀"); }
        });
        expectValidation(new Runnable() {
            @Override public void run() { service.create(owner, "&a12345"); }
        });

        final GuildView guild = service.create(owner, "&a1234");
        expectValidation(new Runnable() {
            @Override public void run() { service.rename(guild.getId(), "&b猫😀"); }
        });
        expectValidation(new Runnable() {
            @Override public void run() { service.rename(guild.getId(), "&b12345"); }
        });
    }

    @Test
    public void configuredTitleAndTagMaximumsApplyToAllPlayerInputPaths() {
        final BukkitGuildService service = started(new GuildValidationPolicy(1, 16, 2, 2));
        final UUID owner = UUID.randomUUID();
        final long guildId = service.create(owner, "Guild").getId();

        service.setTitle(guildId, owner, MemberTitle.of("&a😀A"));
        service.setTag(guildId, "&b😀A");
        expectValidation(new Runnable() {
            @Override public void run() { service.setTitleText(guildId, owner, "&cABC"); }
        });
        expectValidation(new Runnable() {
            @Override public void run() { service.setTitle(guildId, owner, MemberTitle.of("&cABC")); }
        });
        expectValidation(new Runnable() {
            @Override public void run() { service.setTag(guildId, "&dABC"); }
        });
    }

    @Test
    public void loadsCoreSafeNamesOutsideCurrentPolicyAndAppliesPolicyOnRename() {
        UUID owner = UUID.randomUUID();
        Guild stored = new Guild(new GuildId(0L), new GuildName("LegacyName"), owner);
        InMemoryGuildRepository repository = new InMemoryGuildRepository();
        repository.open();
        repository.create(stored);
        BukkitGuildService service = new BukkitGuildService(repository, new java.util.function.BooleanSupplier() {
            @Override public boolean getAsBoolean() { return true; }
        }, new GuildCapacity(Integer.MAX_VALUE, 0), new GuildValidationPolicy(1, 4, 2, 2));

        service.startWithLoaded(repository.loadAll());
        assertEquals("LegacyName", service.findById(1L).get().getNamePlain());
        service.rename(1L, "Next");
        expectValidation(new Runnable() {
            @Override public void run() { service.rename(1L, "TooLong"); }
        });
    }

    private static BukkitGuildService started(GuildValidationPolicy policy) {
        InMemoryGuildRepository repository = new InMemoryGuildRepository();
        repository.open();
        BukkitGuildService service = new BukkitGuildService(repository, new java.util.function.BooleanSupplier() {
            @Override public boolean getAsBoolean() { return true; }
        }, new GuildCapacity(Integer.MAX_VALUE, 0), policy);
        service.startWithLoaded(Collections.<Guild>emptyList());
        return service;
    }

    private static void expectValidation(Runnable operation) {
        try {
            operation.run();
            fail("Expected configured length validation failure");
        } catch (GuildServiceException expected) {
            // expected
        }
    }
}
