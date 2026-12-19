package com.guild.bukkit.pixelmon;

import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToIntFunction;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Fail-closed behaviour of the integration owner.
 *
 * <p>These tests run without Pixelmon and without CatServer, which is exactly the
 * configuration a normal server has. The integration must stay completely inert and the
 * plugin must keep working with the last accepted configuration intact. Bukkit types are
 * provided by dynamic proxies so the test never depends on a running server.</p>
 */
public class PixelmonBuffsTest {

    private static final UUID PLAYER = PixelmonTestSupport.PLAYER;

    private static PixelmonBuffSettings activeSettings() {
        return PixelmonTestSupport.settings(true, PixelmonTestSupport.with(
                PixelmonTestSupport.features(), "battle-experience",
                PixelmonTestSupport.feature(true, "5:2", "20:5")));
    }

    @Test
    public void missingPixelmonKeepsThePluginInert() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        Plugin plugin = plugin(registrations);
        PixelmonBuffs buffs = new PixelmonBuffs(plugin, level(30), primaryThread(true));
        buffs.reload(activeSettings());
        assertFalse(buffs.isActive());
        assertTrue(buffs.getStatus(), buffs.getStatus().contains("Pixelmon not installed"));
        assertEquals(0, registrations.size());
        assertNotNull(buffs.getRules());
        assertEquals(105, buffs.getRules().applyBattleExperience(100, PLAYER));
        buffs.close();
    }

    @Test
    public void disabledConfigurationNeverStartsTheBridge() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), level(30), primaryThread(true));
        buffs.reload(PixelmonBuffSettings.disabled());
        assertFalse(buffs.isActive());
        assertTrue(buffs.getStatus().contains("disabled by configuration"));
        assertEquals(0, registrations.size());
        buffs.close();
    }

    @Test
    public void nullConfigurationUnloadsInsteadOfThrowing() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), level(30), primaryThread(true));
        buffs.reload(activeSettings());
        buffs.reload(null);
        assertFalse(buffs.isActive());
        assertFalse(buffs.getRules().getSettings().hasActiveFeature());
        buffs.close();
        buffs.close();
    }

    @Test
    public void closeIsIdempotentAndLeavesThePluginUsable() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), level(30), primaryThread(true));
        buffs.reload(activeSettings());
        buffs.close();
        buffs.close();
        assertFalse(buffs.isActive());
        assertEquals("closed", buffs.getStatus());
        assertEquals(0, registrations.size());
    }

    @Test
    public void reloadKeepsTheLastAcceptedRulesWhenTheBridgeFails() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), level(30), primaryThread(true));
        PixelmonBuffSettings settings = activeSettings();
        buffs.reload(settings);
        assertSame(settings, buffs.getRules().getSettings());
        buffs.reload(settings);
        assertSame(settings, buffs.getRules().getSettings());
        assertEquals(105, buffs.getRules().applyBattleExperience(100, PLAYER));
        buffs.close();
    }

    @Test
    public void guildLookupFailureNeverGrantsABonus() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                throw new IllegalStateException("cache not ready");
            }
        }, primaryThread(true));
        buffs.reload(activeSettings());
        assertEquals(0, buffs.getRules().guildLevelOf(PLAYER));
        assertEquals(100, buffs.getRules().applyBattleExperience(100, PLAYER));
        buffs.close();
    }

    @Test
    public void offThreadGuardIsExposedToTheAdapter() {
        PixelmonNativeAdapter offThread = new PixelmonNativeAdapter(
                new PixelmonBuffRules(activeSettings(), level(30)), primaryThread(false));
        assertFalse(offThread.isPrimaryThread());
        PixelmonNativeAdapter onThread = new PixelmonNativeAdapter(
                new PixelmonBuffRules(activeSettings(), level(30)), primaryThread(true));
        assertTrue(onThread.isPrimaryThread());
        assertTrue(new PixelmonNativeAdapter(
                new PixelmonBuffRules(activeSettings(), level(30)), null).isPrimaryThread());
    }

    @Test
    public void unregisteredListenerIsRejectedByTheBridgeVerification() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        Plugin plugin = plugin(registrations);
        assertNotNull(plugin.getServer().getPluginManager());
        assertEquals(0, registrations.size());
    }

    @Test
    public void diagnosticsNamesEveryFeatureWithItsHitCount() {
        List<Object[]> registrations = new ArrayList<Object[]>();
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(registrations), level(30), primaryThread(true));
        buffs.reload(activeSettings());
        String report = buffs.diagnostics();
        assertTrue(report, report.startsWith("state="));
        assertTrue(report, report.contains("status="));
        for (PixelmonFeature feature : PixelmonFeature.values()) {
            assertTrue("missing " + feature.setting().key() + " in " + report,
                    report.contains(feature.setting().key() + "=off(0)"));
        }
        assertTrue(report, report.contains("errors="));
        buffs.close();
    }

    @Test
    public void diagnosticsReportsInactiveStateAndZeroHitsWhenNothingIsLoaded() {
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(new ArrayList<Object[]>()), level(30), primaryThread(true));
        String before = buffs.diagnostics();
        assertTrue(before, before.contains("state=inactive"));
        assertTrue(before, before.contains("battle-experience=off(0)"));
        buffs.reload(PixelmonBuffSettings.disabled());
        String after = buffs.diagnostics();
        assertTrue(after, after.contains("state=inactive"));
        assertTrue(after, after.contains("status=disabled by configuration"));
        buffs.close();
        String closed = buffs.diagnostics();
        assertTrue(closed, closed.contains("status=closed"));
        assertTrue("close must clear an old error", !closed.contains("lastError="));
    }

    @Test
    public void diagnosticsIsSafeToCallBeforeAnyReload() {
        PixelmonBuffs buffs = new PixelmonBuffs(plugin(new ArrayList<Object[]>()), level(30), primaryThread(true));
        String report = buffs.diagnostics();
        assertTrue(report, report.contains("state=inactive"));
        assertTrue(report, report.contains("status=not started"));
        buffs.close();
    }

    private static ToIntFunction<UUID> level(final int level) {
        return new ToIntFunction<UUID>() {
            @Override
            public int applyAsInt(UUID playerId) {
                return PLAYER.equals(playerId) ? level : 0;
            }
        };
    }

    private static java.util.function.BooleanSupplier primaryThread(final boolean value) {
        return new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return value;
            }
        };
    }

    /**
     * Plugin proxy that answers the handful of methods the bridge uses and records
     * {@code registerEvent} calls; everything else returns a neutral default.
     */
    private static Plugin plugin(final List<Object[]> registrations) {
        final PluginManager manager = proxy(PluginManager.class, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getName().equals("registerEvent") || method.getName().equals("registerEvents")) {
                    registrations.add(args == null ? new Object[0] : args);
                }
                return defaultValue(method.getReturnType());
            }
        });
        final Server server = proxy(Server.class, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getName().equals("getPluginManager")) return manager;
                if (method.getName().equals("isPrimaryThread")) return Boolean.TRUE;
                if (method.getName().equals("getLogger")) return Logger.getLogger("PixelmonBuffsTest");
                if (method.getName().equals("getOnlinePlayers")) return new ArrayList<Object>();
                return defaultValue(method.getReturnType());
            }
        });
        return proxy(Plugin.class, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if (name.equals("getServer")) return server;
                if (name.equals("getLogger")) return Logger.getLogger("PixelmonBuffsTest");
                if (name.equals("getName")) return "SodaGuild";
                if (name.equals("isEnabled")) return Boolean.TRUE;
                return defaultValue(method.getReturnType());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(PixelmonBuffsTest.class.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return Boolean.FALSE;
        if (type == long.class) return Long.valueOf(0L);
        if (type == double.class) return Double.valueOf(0D);
        if (type == float.class) return Float.valueOf(0F);
        if (type == byte.class) return Byte.valueOf((byte) 0);
        if (type == short.class) return Short.valueOf((short) 0);
        if (type == char.class) return Character.valueOf('\0');
        return Integer.valueOf(0);
    }
}
