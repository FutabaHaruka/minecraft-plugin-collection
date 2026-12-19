package com.pixelmonmod.pixelmon.api.events.moveskills;

import com.guild.bukkit.pixelmon.FakeForgeEvent;

/**
 * Test stand-in for the native {@code MoveSkillCooldownEvent} of Pixelmon 8.4.2.
 *
 * <p>The late-observer chain compares classes exactly and reads the inherited Forge
 * cancellation flag, so a minimal event with the right name is enough to prove an event
 * is seen once.</p>
 */
public class MoveSkillCooldownEvent extends FakeForgeEvent {

    public MoveSkillCooldownEvent() {
    }

    public MoveSkillCooldownEvent(boolean canceled) {
        super(canceled);
    }
}
