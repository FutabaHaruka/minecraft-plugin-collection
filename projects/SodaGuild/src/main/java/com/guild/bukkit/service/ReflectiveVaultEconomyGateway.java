package com.guild.bukkit.service;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Vault economy bridge with no compile-time Vault dependency. The Vault service is
 * looked up by its API class name only after the soft dependency has enabled.
 */
public final class ReflectiveVaultEconomyGateway implements EconomyGateway {
    private final JavaPlugin plugin;
    private final Object economy;
    private final Method withdrawPlayer;
    private final Method depositPlayer;
    private final Method currencyNamePlural;
    private final Method currencyNameSingular;
    private final Method transactionSuccess;

    private ReflectiveVaultEconomyGateway(JavaPlugin plugin, Object economy, Method withdrawPlayer,
                                         Method depositPlayer, Method currencyNamePlural,
                                         Method currencyNameSingular, Method transactionSuccess) {
        this.plugin = plugin;
        this.economy = economy;
        this.withdrawPlayer = withdrawPlayer;
        this.depositPlayer = depositPlayer;
        this.currencyNamePlural = currencyNamePlural;
        this.currencyNameSingular = currencyNameSingular;
        this.transactionSuccess = transactionSuccess;
    }

    public static EconomyGateway discover(JavaPlugin plugin) {
        if (plugin == null || plugin.getServer().getPluginManager().getPlugin("Vault") == null) {
            return new UnavailableEconomyGateway();
        }
        try {
            ClassLoader loader = plugin.getServer().getPluginManager().getPlugin("Vault").getClass().getClassLoader();
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy", false, loader);
            Method registrationMethod = plugin.getServer().getServicesManager().getClass()
                    .getMethod("getRegistration", Class.class);
            Object registration = registrationMethod.invoke(plugin.getServer().getServicesManager(), economyClass);
            if (!(registration instanceof RegisteredServiceProvider)) {
                return new UnavailableEconomyGateway();
            }
            Object economy = ((RegisteredServiceProvider<?>) registration).getProvider();
            if (economy == null) {
                return new UnavailableEconomyGateway();
            }
            Method withdraw = economyClass.getMethod("withdrawPlayer", OfflinePlayer.class, double.class);
            Method deposit = economyClass.getMethod("depositPlayer", OfflinePlayer.class, double.class);
            Method plural = optionalMethod(economyClass, "currencyNamePlural");
            Method singular = optionalMethod(economyClass, "currencyNameSingular");
            Method responseSuccess = withdraw.getReturnType().getMethod("transactionSuccess");
            return new ReflectiveVaultEconomyGateway(plugin, economy, withdraw, deposit, plural, singular, responseSuccess);
        } catch (ReflectiveOperationException exception) {
            plugin.getLogger().warning("Vault 已加载但没有可用 Economy 服务: " + exception.getMessage());
            return new UnavailableEconomyGateway();
        }
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String currencyName() {
        try {
            Method method = currencyNamePlural != null ? currencyNamePlural : currencyNameSingular;
            if (method == null) return "currency";
            Object value = method.invoke(economy);
            return value == null ? "currency" : String.valueOf(value);
        } catch (ReflectiveOperationException exception) {
            return "currency";
        }
    }

    @Override
    public boolean withdraw(UUID playerId, long amount) {
        return transact(withdrawPlayer, playerId, amount);
    }

    @Override
    public boolean deposit(UUID playerId, long amount) {
        return transact(depositPlayer, playerId, amount);
    }

    private boolean transact(Method operation, UUID playerId, long amount) {
        if (playerId == null || amount <= 0L || amount > 9007199254740991L) {
            return false;
        }
        OfflinePlayer player = plugin.getServer().getOfflinePlayer(playerId);
        final Object response;
        try {
            response = operation.invoke(economy, player, Double.valueOf(amount));
        } catch (IllegalAccessException exception) {
            plugin.getLogger().warning("Vault 货币操作无法发起。");
            return false;
        } catch (InvocationTargetException exception) {
            throw new GuildServiceException("Vault 未确认货币操作结果。", exception.getCause());
        }
        if (response == null) {
            throw new GuildServiceException("Vault 未返回货币操作结果。");
        }
        try {
            return Boolean.TRUE.equals(transactionSuccess.invoke(response));
        } catch (ReflectiveOperationException exception) {
            throw new GuildServiceException("无法读取 Vault 货币操作结果。", exception);
        }
    }

    private static Method optionalMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
