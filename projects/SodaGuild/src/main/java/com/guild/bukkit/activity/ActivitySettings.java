package com.guild.bukkit.activity;

import org.bukkit.configuration.ConfigurationSection;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable, fully validated {@code activity.guild-online} configuration.
 *
 * <p>Parsing is all-or-nothing: a rejected file keeps the previous runtime settings, and nothing is
 * applied until the parse succeeded. A server that has no {@code activity.guild-online} section at
 * all keeps the feature disabled, which is the behaviour existing installations rely on.
 */
public final class ActivitySettings {
    public enum RewardType { GUILD_EXPERIENCE, MONEY, PLAYER_EXPERIENCE, COMMAND }

    public enum Executor { CONSOLE, OP }

    private static final int MAX_INTERVAL_MINUTES = 1440;
    private static final int MAX_TIERS_PER_DAY = 64;
    private static final long MAX_AMOUNT = 1000000000L;
    private static final long MAX_PLAYER_EXPERIENCE = 1000000L;
    private static final int MAX_COMMAND_LENGTH = 256;
    private static final int MAX_REWARDS_PER_TIER = 8;
    private static final int MAX_GOLD_EQUIVALENT = 1000000000;

    /** One configured reward item of one tier. */
    public static final class Reward {
        private final String id;
        private final RewardType type;
        private final long amount;
        private final long goldEquivalent;
        private final Executor executor;
        private final UUID opAccount;
        private final CommandTemplate command;

        private Reward(String id, RewardType type, long amount, long goldEquivalent, Executor executor,
                       UUID opAccount, CommandTemplate command) {
            this.id = id;
            this.type = type;
            this.amount = amount;
            this.goldEquivalent = goldEquivalent;
            this.executor = executor;
            this.opAccount = opAccount;
            this.command = command;
        }

        /** Stable key of this item inside a tier; part of the ledger unique key. */
        public String getId() {
            return id;
        }

        public RewardType getType() {
            return type;
        }

        /** Guild experience, money amount or player experience points, resolved at parse time. */
        public long getAmount() {
            return amount;
        }

        /** The configured gold reference, or {@code 0} when {@code amount} was used instead. */
        public long getGoldEquivalent() {
            return goldEquivalent;
        }

        public Executor getExecutor() {
            return executor;
        }

        /** The configured operator account for {@link Executor#OP}, otherwise {@code null}. */
        public UUID getOpAccount() {
            return opAccount;
        }

        public CommandTemplate getCommand() {
            return command;
        }

        /** Short human readable label used by player notifications and the GUI. */
        public String describe() {
            switch (type) {
                case GUILD_EXPERIENCE:
                    return "公会经验 " + amount;
                case MONEY:
                    return "金币 " + amount;
                case PLAYER_EXPERIENCE:
                    return "原版经验 " + amount;
                default:
                    return executor == Executor.OP ? "指定 OP 命令" : "控制台命令";
            }
        }
    }

    private final boolean enabled;
    private final int intervalMinutes;
    private final int tiersPerDay;
    private final ZoneId zone;
    private final List<Reward> baseRewards;
    private final Map<Integer, List<Reward>> tierRewards;
    private final String signature;

    private ActivitySettings(boolean enabled, int intervalMinutes, int tiersPerDay, ZoneId zone,
                             List<Reward> baseRewards, Map<Integer, List<Reward>> tierRewards) {
        this.enabled = enabled;
        this.intervalMinutes = intervalMinutes;
        this.tiersPerDay = tiersPerDay;
        this.zone = zone;
        this.baseRewards = Collections.unmodifiableList(new ArrayList<Reward>(baseRewards));
        this.tierRewards = Collections.unmodifiableMap(new LinkedHashMap<Integer, List<Reward>>(tierRewards));
        this.signature = buildSignature(intervalMinutes, tiersPerDay, zone, this.baseRewards, this.tierRewards);
    }

    /**
     * A stable fingerprint of everything that may only change at the next settlement day: the
     * interval, the daily tier count, the zone and every reward item.
     */
    public String getSignature() {
        return signature;
    }

    private static String buildSignature(int intervalMinutes, int tiersPerDay, ZoneId zone,
                                         List<Reward> baseRewards, Map<Integer, List<Reward>> tierRewards) {
        StringBuilder signature = new StringBuilder(128);
        signature.append(intervalMinutes).append('|').append(tiersPerDay).append('|').append(zone.getId());
        appendRewards(signature, "base", baseRewards);
        for (Map.Entry<Integer, List<Reward>> entry : tierRewards.entrySet()) {
            appendRewards(signature, "tier" + entry.getKey(), entry.getValue());
        }
        return signature.toString();
    }

    private static void appendRewards(StringBuilder signature, String label, List<Reward> rewards) {
        signature.append('|').append(label).append('=');
        for (Reward reward : rewards) {
            signature.append(reward.getId()).append(',').append(reward.getType()).append(',')
                    .append(reward.getAmount()).append(',').append(reward.getGoldEquivalent()).append(',')
                    .append(reward.getExecutor()).append(',')
                    .append(reward.getOpAccount() == null ? "" : reward.getOpAccount()).append(',')
                    .append(reward.getCommand() == null ? "" : reward.getCommand().getRaw()).append(';');
        }
    }

    /** A disabled configuration that keeps the documented defaults; used when the section is absent. */
    public static ActivitySettings disabled() {
        return new ActivitySettings(false, 30, 4, ZoneId.of("Asia/Shanghai"),
                Collections.<Reward>emptyList(), Collections.<Integer, List<Reward>>emptyMap());
    }

    /**
     * Parses {@code activity.guild-online}. A missing section keeps the feature disabled.
     *
     * @param referenceGold   {@code guild.experience-cost}, the gold side of the purchase reference
     * @param referenceAmount {@code guild.experience-amount}, the experience side of that reference
     * @throws IllegalArgumentException when any value is out of range or inconsistent
     */
    public static ActivitySettings fromConfig(ConfigurationSection section, long referenceGold, long referenceAmount) {
        if (section == null) {
            return disabled();
        }
        return fromValues(values(section), referenceGold, referenceAmount);
    }

    /** Package-visible pure parser used by tests without a Bukkit server. */
    public static ActivitySettings fromValues(Map<String, Object> values, long referenceGold, long referenceAmount) {
        if (values == null) {
            throw new NullPointerException("values");
        }
        if (values.isEmpty()) {
            return disabled();
        }
        boolean enabled = bool(values.get("enabled"), false);
        int intervalMinutes = intervalMinutes(values);
        int tiersPerDay = intValue(values.get("tiers-per-day"), 4, "tiers-per-day");
        if (tiersPerDay < 1 || tiersPerDay > MAX_TIERS_PER_DAY) {
            throw new IllegalArgumentException("tiers-per-day 必须在 1 到 " + MAX_TIERS_PER_DAY + " 之间");
        }
        ZoneId zone = zone(values.get("timezone"));
        List<Reward> base = parseRewards(values.get("rewards"), "rewards", referenceGold, referenceAmount);
        Map<Integer, List<Reward>> overrides = parseTierOverrides(values.get("tiers"), tiersPerDay,
                referenceGold, referenceAmount);
        if (enabled && base.isEmpty() && overrides.size() < tiersPerDay) {
            throw new IllegalArgumentException(overrides.isEmpty()
                    ? "activity.guild-online 已启用但没有任何奖励配置"
                    : "activity.guild-online 需要配置基础 rewards 或为每一档配置 tiers 奖励");
        }
        return new ActivitySettings(enabled, intervalMinutes, tiersPerDay, zone, base, overrides);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getIntervalMinutes() {
        return intervalMinutes;
    }

    /** The tier interval in milliseconds; always positive. */
    public long getIntervalMillis() {
        return intervalMinutes * 60000L;
    }

    /** The tier interval in nanoseconds; the unit the online clock accumulates in. */
    public long getIntervalNanos() {
        return intervalMinutes * 60000000000L;
    }

    public int getTiersPerDay() {
        return tiersPerDay;
    }

    public ZoneId getZone() {
        return zone;
    }

    public List<Reward> getBaseRewards() {
        return baseRewards;
    }

    /** The reward list of one 1-based tier: the override when configured, otherwise the base list. */
    public List<Reward> rewardsForTier(int tier) {
        List<Reward> override = tierRewards.get(Integer.valueOf(tier));
        return override == null ? baseRewards : override;
    }

    /** True when the tier has its own list instead of the shared base list. */
    public boolean hasTierOverride(int tier) {
        return tierRewards.containsKey(Integer.valueOf(tier));
    }

    public Set<Integer> overrideTiers() {
        return Collections.unmodifiableSet(new LinkedHashSet<Integer>(tierRewards.keySet()));
    }

    /** The calendar day of an instant in the configured zone. */
    public LocalDate dayOf(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate();
    }

    /** The first instant of the next day in the configured zone; DST-safe via {@code atStartOfDay}. */
    public long nextDayStartMillis(long epochMillis) {
        ZonedDateTime now = Instant.ofEpochMilli(epochMillis).atZone(zone);
        return now.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    /**
     * The documented equivalent conversion: {@code floor(gold * referenceAmount / referenceGold)}.
     * The arithmetic is done in {@link BigInteger} so a large configuration can never overflow.
     */
    public static long goldEquivalentToGuildExperience(long gold, long referenceGold, long referenceAmount) {
        if (gold <= 0L) {
            throw new IllegalArgumentException("gold-equivalent 必须为正数");
        }
        if (referenceGold <= 0L || referenceAmount <= 0L) {
            throw new IllegalArgumentException("gold-equivalent 需要 guild.experience-cost 与 "
                    + "guild.experience-amount 均为正数");
        }
        BigInteger result = BigInteger.valueOf(gold)
                .multiply(BigInteger.valueOf(referenceAmount))
                .divide(BigInteger.valueOf(referenceGold));
        if (result.signum() <= 0) {
            throw new IllegalArgumentException("gold-equivalent 折算后的公会经验为 0，请提高 gold-equivalent");
        }
        if (result.bitLength() > 62) {
            throw new IllegalArgumentException("gold-equivalent 折算后的公会经验过大");
        }
        return result.longValue();
    }

    private static int intervalMinutes(Map<String, Object> values) {
        Object seconds = values.get("interval-seconds");
        if (seconds != null) {
            long parsed = longValue(seconds, "interval-seconds");
            if (parsed <= 0L || parsed > MAX_INTERVAL_MINUTES * 60L) {
                throw new IllegalArgumentException("interval-seconds 必须在 1 到 " + (MAX_INTERVAL_MINUTES * 60L) + " 之间");
            }
            return (int) ((parsed + 59L) / 60L);
        }
        int minutes = intValue(values.get("interval-minutes"), 30, "interval-minutes");
        if (minutes < 1 || minutes > MAX_INTERVAL_MINUTES) {
            throw new IllegalArgumentException("interval-minutes 必须在 1 到 " + MAX_INTERVAL_MINUTES + " 之间");
        }
        return minutes;
    }

    private static ZoneId zone(Object raw) {
        String name = raw == null ? "Asia/Shanghai" : String.valueOf(raw).trim();
        if (name.length() == 0) {
            throw new IllegalArgumentException("timezone 不能为空");
        }
        try {
            return ZoneId.of(name);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("timezone 不是有效时区: " + name, invalid);
        }
    }

    private static Map<Integer, List<Reward>> parseTierOverrides(Object raw, int tiersPerDay,
                                                                long referenceGold, long referenceAmount) {
        Map<Integer, List<Reward>> overrides = new LinkedHashMap<Integer, List<Reward>>();
        if (raw == null) {
            return overrides;
        }
        if (!(raw instanceof Map)) {
            throw new IllegalArgumentException("tiers 必须是档位到奖励列表的映射");
        }
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
            int tier;
            try {
                tier = Integer.parseInt(String.valueOf(entry.getKey()).trim());
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("tiers 的键必须是档位序号: " + entry.getKey(), invalid);
            }
            if (tier < 1 || tier > tiersPerDay) {
                throw new IllegalArgumentException("tiers 的档位 " + tier + " 超出 1 到 " + tiersPerDay + " 的范围");
            }
            Object value = entry.getValue();
            Object rewardList = value instanceof Map ? ((Map<?, ?>) value).get("rewards") : value;
            String path = "tiers." + tier;
            List<Reward> rewards = parseRewards(rewardList, path, referenceGold, referenceAmount);
            if (rewards.isEmpty()) {
                throw new IllegalArgumentException(path + " 的奖励列表不能为空");
            }
            overrides.put(Integer.valueOf(tier), rewards);
        }
        return overrides;
    }

    private static List<Reward> parseRewards(Object raw, String path, long referenceGold, long referenceAmount) {
        List<Reward> rewards = new ArrayList<Reward>();
        if (raw == null) {
            return rewards;
        }
        List<Object> items = new ArrayList<Object>();
        if (raw instanceof Iterable) {
            for (Object item : (Iterable<?>) raw) {
                items.add(item);
            }
        } else {
            items.add(raw);
        }
        if (items.size() > MAX_REWARDS_PER_TIER) {
            throw new IllegalArgumentException(path + " 最多支持 " + MAX_REWARDS_PER_TIER + " 个奖励项");
        }
        Set<String> ids = new LinkedHashSet<String>();
        int index = 0;
        for (Object item : items) {
            if (!(item instanceof Map)) {
                throw new IllegalArgumentException(path + " 的每个奖励项必须是映射");
            }
            Reward reward = parseReward((Map<?, ?>) item, path + "[" + index + "]",
                    "reward-" + (index + 1), referenceGold, referenceAmount);
            if (!ids.add(reward.getId())) {
                throw new IllegalArgumentException(path + " 中存在重复的奖励 id: " + reward.getId());
            }
            rewards.add(reward);
            index++;
        }
        return rewards;
    }

    private static Reward parseReward(Map<?, ?> item, String path, String defaultId,
                                      long referenceGold, long referenceAmount) {
        Object rawId = item.get("id");
        String id = rawId == null ? defaultId : String.valueOf(rawId).trim();
        if (id.length() == 0) {
            throw new IllegalArgumentException(path + ".id 不能为空");
        }
        if (id.length() > 32) {
            throw new IllegalArgumentException(path + ".id 最长 32 个字符");
        }
        RewardType type;
        Object rawType = item.get("type");
        if (rawType == null) {
            throw new IllegalArgumentException(path + ".type 不能为空");
        }
        try {
            type = RewardType.valueOf(String.valueOf(rawType).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(path + ".type 必须是 GUILD_EXPERIENCE、MONEY、"
                    + "PLAYER_EXPERIENCE 或 COMMAND", invalid);
        }
        switch (type) {
            case GUILD_EXPERIENCE:
                return guildExperienceReward(item, path, id, referenceGold, referenceAmount);
            case MONEY:
                return new Reward(id, type, boundedAmount(item, path, MAX_AMOUNT), 0L, null, null, null);
            case PLAYER_EXPERIENCE:
                return new Reward(id, type, boundedAmount(item, path, MAX_PLAYER_EXPERIENCE), 0L, null, null, null);
            default:
                return commandReward(item, path, id);
        }
    }

    private static Reward guildExperienceReward(Map<?, ?> item, String path, String id,
                                                long referenceGold, long referenceAmount) {
        boolean hasGold = item.get("gold-equivalent") != null;
        boolean hasAmount = item.get("amount") != null;
        if (hasGold == hasAmount) {
            throw new IllegalArgumentException(path + " 的 gold-equivalent 与 amount 必须二选一");
        }
        if (hasGold) {
            long gold = longValue(item.get("gold-equivalent"), path + ".gold-equivalent");
            if (gold <= 0L || gold > MAX_GOLD_EQUIVALENT) {
                throw new IllegalArgumentException(path + ".gold-equivalent 必须在 1 到 " + MAX_GOLD_EQUIVALENT + " 之间");
            }
            long experience = goldEquivalentToGuildExperience(gold, referenceGold, referenceAmount);
            if (experience > MAX_AMOUNT) {
                throw new IllegalArgumentException(path + " 折算后的公会经验超出上限");
            }
            return new Reward(id, RewardType.GUILD_EXPERIENCE, experience, gold, null, null, null);
        }
        return new Reward(id, RewardType.GUILD_EXPERIENCE, boundedAmount(item, path, MAX_AMOUNT), 0L, null, null, null);
    }

    private static Reward commandReward(Map<?, ?> item, String path, String id) {
        Executor executor;
        Object rawExecutor = item.get("executor");
        if (rawExecutor == null) {
            executor = Executor.CONSOLE;
        } else {
            try {
                executor = Executor.valueOf(String.valueOf(rawExecutor).trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(path + ".executor 必须是 CONSOLE 或 OP", invalid);
            }
        }
        Object rawCommand = item.get("command");
        if (rawCommand == null) {
            throw new IllegalArgumentException(path + ".command 不能为空");
        }
        String command = String.valueOf(rawCommand);
        if (command.trim().length() == 0) {
            throw new IllegalArgumentException(path + ".command 不能为空");
        }
        if (command.length() > MAX_COMMAND_LENGTH) {
            throw new IllegalArgumentException(path + ".command 最长 " + MAX_COMMAND_LENGTH + " 个字符");
        }
        CommandTemplate template = CommandTemplate.parse(command);
        UUID opAccount = null;
        if (executor == Executor.OP) {
            Object rawAccount = item.get("op-account");
            if (rawAccount == null) {
                throw new IllegalArgumentException(path + " 使用 OP 执行器时必须配置 op-account");
            }
            try {
                opAccount = UUID.fromString(String.valueOf(rawAccount).trim());
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(path + ".op-account 不是有效的 UUID", invalid);
            }
        }
        return new Reward(id, RewardType.COMMAND, 0L, 0L, executor, opAccount, template);
    }

    private static long boundedAmount(Map<?, ?> item, String path, long maximum) {
        if (item.get("amount") == null) {
            throw new IllegalArgumentException(path + ".amount 不能为空");
        }
        long amount = longValue(item.get("amount"), path + ".amount");
        if (amount < 1L || amount > maximum) {
            throw new IllegalArgumentException(path + ".amount 必须在 1 到 " + maximum + " 之间");
        }
        return amount;
    }

    private static boolean bool(Object raw, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        return Boolean.parseBoolean(String.valueOf(raw).trim());
    }

    private static int intValue(Object raw, int defaultValue, String name) {
        if (raw == null) {
            return defaultValue;
        }
        long parsed = longValue(raw, name);
        if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(name + " 超出整数范围");
        }
        return (int) parsed;
    }

    private static long longValue(Object raw, String name) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(name + " 必须是整数", invalid);
        }
    }

    private static Map<String, Object> values(ConfigurationSection section) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
            Object value = entry.getValue();
            result.put(entry.getKey(), value instanceof ConfigurationSection
                    ? values((ConfigurationSection) value) : value);
        }
        return result;
    }
}
