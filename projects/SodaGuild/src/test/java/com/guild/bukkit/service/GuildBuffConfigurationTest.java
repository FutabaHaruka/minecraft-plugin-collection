package com.guild.bukkit.service;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GuildBuffConfigurationTest {
    @Test
    public void parsesLegacyPotionCommandDefinitionAndRequiresExactLevel() {
        Map<String, Object> level = new LinkedHashMap<String, Object>();
        level.put("type", "both");
        level.put("effects", Arrays.<Object>asList("SPEED:1", "FAST_DIGGING:2"));
        level.put("grant-interval-seconds", Long.valueOf(15L));
        level.put("duration", Long.valueOf(8L));
        level.put("commands", Arrays.<Object>asList("say %player%", "eco give %player% 1"));
        Map<Integer, Map<String, Object>> levels = new LinkedHashMap<Integer, Map<String, Object>>();
        levels.put(Integer.valueOf(3), level);

        GuildBuffConfiguration configuration = GuildBuffConfiguration.fromValues(true, 60000L, levels);
        GuildBuffConfiguration.Definition parsed = configuration.forLevel(3);
        assertTrue(configuration.isEnabled());
        assertNotNull(parsed);
        assertEquals(GuildBuffConfiguration.Mode.BOTH, parsed.getMode());
        assertEquals(Integer.valueOf(1), parsed.getEffects().get("SPEED"));
        assertEquals(Integer.valueOf(2), parsed.getEffects().get("FAST_DIGGING"));
        assertEquals(15000L, parsed.getGrantIntervalMillis());
        assertEquals(160, parsed.getDurationTicks());
        assertEquals(2, parsed.getCommands().size());
        assertNull(configuration.forLevel(2));
    }

    @Test
    public void supportsSectionStyleEffectsAndExplicitNoneMode() {
        Map<String, Object> effects = new LinkedHashMap<String, Object>();
        effects.put("JUMP", Integer.valueOf(3));
        Map<String, Object> potion = new LinkedHashMap<String, Object>();
        potion.put("type", "POTION");
        potion.put("effects", effects);
        Map<String, Object> none = new LinkedHashMap<String, Object>();
        none.put("type", "NONE");
        Map<Integer, Map<String, Object>> levels = new LinkedHashMap<Integer, Map<String, Object>>();
        levels.put(Integer.valueOf(1), potion);
        levels.put(Integer.valueOf(2), none);

        GuildBuffConfiguration configuration = GuildBuffConfiguration.fromValues(true, 30000L, levels);
        assertEquals(Integer.valueOf(3), configuration.forLevel(1).getEffects().get("JUMP"));
        assertEquals(GuildBuffConfiguration.Mode.NONE, configuration.forLevel(2).getMode());
        assertFalse(configuration.forLevel(2).getCommands().iterator().hasNext());
    }
}
