package com.guild.persistence;

/**
 * One configured external reward item to persist as pending during settlement.
 *
 * <p>{@code rewardId} is the stable key of the item inside the reviewed local reward configuration and is
 * part of the ledger idempotency key. {@code policySignature} is a fingerprint of the approved policy of
 * that item; a stored item is only dispatched while the locally reviewed configuration still produces the
 * same fingerprint, so an edited command template can never run a stale pending record. Command text is
 * never carried here, so neither the database nor a snapshot ever holds an executable command string.</p>
 */
public final class ActivityRewardSpec {
    public static final int MAX_REWARD_ID_LENGTH = 32;
    public static final int MAX_POLICY_SIGNATURE_LENGTH = 64;

    private final ActivityRewardType type;
    private final Long amount;
    private final String rewardId;
    private final String policySignature;

    public ActivityRewardSpec(ActivityRewardType type, Long amount, String rewardId, String policySignature) {
        if (type == null) { throw new NullPointerException("type"); }
        if (!type.isExternal()) {
            throw new IllegalArgumentException("GUILD_EXPERIENCE is applied inside the settlement transaction,"
                    + " not as a pending external reward item");
        }
        if (rewardId == null || rewardId.trim().isEmpty()) {
            throw new IllegalArgumentException("rewardId must not be empty");
        }
        if (rewardId.length() > MAX_REWARD_ID_LENGTH) {
            throw new IllegalArgumentException("rewardId must be at most " + MAX_REWARD_ID_LENGTH + " characters");
        }
        if (policySignature == null || policySignature.trim().isEmpty()) {
            throw new IllegalArgumentException("policySignature must not be empty");
        }
        if (policySignature.length() > MAX_POLICY_SIGNATURE_LENGTH) {
            throw new IllegalArgumentException("policySignature must be at most "
                    + MAX_POLICY_SIGNATURE_LENGTH + " characters");
        }
        if (amount != null && amount.longValue() < 0L) {
            throw new IllegalArgumentException("reward amount must not be negative");
        }
        this.type = type;
        this.amount = amount;
        this.rewardId = rewardId;
        this.policySignature = policySignature;
    }

    public ActivityRewardType getType() { return type; }
    public Long getAmount() { return amount; }
    public String getRewardId() { return rewardId; }
    public String getPolicySignature() { return policySignature; }
}
