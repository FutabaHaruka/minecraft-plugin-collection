package com.guild.bukkit.service;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExperienceContributionBatchTest {
    @Test
    public void mergesRepeatedEventsByStableGuildIdAndPlayerId() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        ExperienceContributionBatch batch = new ExperienceContributionBatch(41L);
        batch.add(first, 2L);
        batch.add(first, 3L);
        ExperienceContributionBatch additional = new ExperienceContributionBatch(41L);
        additional.add(second, 5L);
        batch.merge(additional);

        assertEquals(41L, batch.getGuildId());
        assertEquals(10L, batch.getTotalExperience());
        assertEquals(Long.valueOf(5L), batch.getContributions().get(first));
        assertEquals(Long.valueOf(5L), batch.getContributions().get(second));
        assertFalse(batch.isEmpty());
    }

    @Test(expected = IllegalArgumentException.class)
    public void refusesMergingDifferentGuildIds() {
        ExperienceContributionBatch first = new ExperienceContributionBatch(1L);
        ExperienceContributionBatch second = new ExperienceContributionBatch(2L);
        first.add(UUID.randomUUID(), 1L);
        second.add(UUID.randomUUID(), 1L);
        first.merge(second);
    }

    @Test
    public void startsEmpty() {
        assertTrue(new ExperienceContributionBatch(9L).isEmpty());
    }
}
