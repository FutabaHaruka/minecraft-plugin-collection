package com.pixelmonmod.pixelmon.api.events.moveskills;

import com.guild.bukkit.pixelmon.FakeForgeEvent;

import java.util.function.Consumer;

/**
 * Test stand-in for the native {@code UseMoveSkillEvent} of Pixelmon 8.4.2.
 *
 * <p>Only the two members the guild code reads are present: the public {@code handler}
 * callback field another mod may set and the inherited native cancellation flag. The real
 * class is never on the test class path, so this stand-in lets the listener and the
 * late-observer chain be exercised without a server.</p>
 */
public class UseMoveSkillEvent extends FakeForgeEvent {

    public Consumer handler;

    public UseMoveSkillEvent() {
    }

    public UseMoveSkillEvent(boolean canceled) {
        super(canceled);
    }
}
