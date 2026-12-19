package com.guild.bukkit.service;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Status text of the buff service. The composition is pure so the operator output can be
 * verified without a Bukkit server; the listener default must stay neutral.
 */
public class GuildBuffDiagnosticsTest {

    @Test
    public void reportsOrdinarySwitchAndIntegrationReport() {
        String text = GuildBuffService.describeState(true, true, "state=active; status=active", false);
        assertTrue(text, text.contains("普通BUFF=启用"));
        assertTrue(text, text.contains("服务=运行中"));
        assertTrue(text, text.contains("Pixelmon=state=active; status=active"));
        assertFalse(text, text.contains("state=failed"));
    }

    @Test
    public void reportsDisabledIntegrationWhenNothingIsWired() {
        String text = GuildBuffService.describeState(true, false, null, false);
        assertTrue(text, text.contains("普通BUFF=停用"));
        assertTrue(text, text.contains("Pixelmon=禁用"));
    }

    @Test
    public void keepsAMissingBridgeVisible() {
        String text = GuildBuffService.describeState(true, true,
                "state=inactive; status=no CatServer ForgeEvent bridge; lastError=incompatible", false);
        assertTrue(text, text.contains("state=inactive"));
        assertTrue(text, text.contains("no CatServer ForgeEvent bridge"));
    }

    @Test
    public void failedIntegrationIsNeverReportedAsActive() {
        // Even a listener that still claims "active" is replaced by the failure marker.
        String text = GuildBuffService.describeState(true, true, "state=active; status=active", true);
        assertTrue(text, text.contains("Pixelmon=state=failed"));
        assertFalse(text, text.contains("state=active"));
        assertTrue(text, text.contains("集成回调失败"));
    }

    @Test
    public void reportsAStoppedService() {
        String text = GuildBuffService.describeState(false, false, null, false);
        assertTrue(text, text.contains("服务=已停用"));
    }

    @Test
    public void listenerDefaultDiagnosticsIsNeutralAndNeverEmpty() {
        GuildBuffService.SnapshotListener listener = new GuildBuffService.SnapshotListener() {
            @Override public void onBuffSnapshotApplied(GuildBuffService.Snapshot snapshot) {
                // The default report does not depend on the applied snapshot.
            }
        };
        String report = listener.diagnostics();
        assertNotNull(report);
        assertTrue(report, report.length() > 0);
        assertFalse(report, report.contains("active"));
    }
}
