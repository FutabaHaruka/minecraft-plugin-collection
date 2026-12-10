package com.guild.bukkit.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GuildCapacityTest {
    @Test
    public void growsFromBaseByEachCompletedLevelAndRejectsFullGuilds() {
        GuildCapacity capacity = new GuildCapacity(3, 2);

        assertEquals(3, capacity.memberLimit(1));
        assertEquals(5, capacity.memberLimit(2));
        assertTrue(capacity.canAddMember(1, 2));
        assertFalse(capacity.canAddMember(1, 3));
        assertTrue(capacity.canAddMember(2, 4));
        assertFalse(capacity.canAddMember(2, 5));
    }
}
