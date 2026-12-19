package com.guild.bukkit.pixelmon;

/**
 * Shared base of the test stand-ins for native Forge events: every real Forge event
 * inherits {@code isCanceled()}, which the listener reads from the {@code getForgeEvent()}
 * return type.
 */
public class FakeForgeEvent {

    private boolean canceled;

    public FakeForgeEvent() {
    }

    public FakeForgeEvent(boolean canceled) {
        this.canceled = canceled;
    }

    public boolean isCanceled() {
        return canceled;
    }
}
