package com.guild.bukkit.pixelmon;

/** The optional Pixelmon rules, one entry per configured feature. */
public enum PixelmonFeature {
    BATTLE_EXPERIENCE("com.pixelmonmod.pixelmon.api.events.ExperienceGainEvent",
            PixelmonBuffSettings.Feature.BATTLE_EXPERIENCE),
    CATCH_COMBO_BASELINE("com.pixelmonmod.pixelmon.api.events.battles.CatchComboEvent$ComboIncrement",
            PixelmonBuffSettings.Feature.CATCH_COMBO_BASELINE),
    CAPTURE_RATE("com.pixelmonmod.pixelmon.api.events.CaptureEvent$StartCapture",
            PixelmonBuffSettings.Feature.CAPTURE_RATE),
    BREEDING_SPEED("com.pixelmonmod.pixelmon.api.events.BreedEvent$BreedingTicks",
            PixelmonBuffSettings.Feature.BREEDING_SPEED),
    MOVE_SKILL_COOLDOWN("com.pixelmonmod.pixelmon.api.events.moveskills.MoveSkillCooldownEvent",
            PixelmonBuffSettings.Feature.MOVE_SKILL_COOLDOWN),
    EXTRA_EVS("com.pixelmonmod.pixelmon.api.events.pokemon.EVsGainedEvent",
            PixelmonBuffSettings.Feature.EXTRA_EVS),
    EGG_HATCHING("com.pixelmonmod.pixelmon.api.events.BreedEvent$CollectEgg",
            PixelmonBuffSettings.Feature.EGG_HATCHING);

    private final String eventClassName;
    private final PixelmonBuffSettings.Feature setting;

    PixelmonFeature(String eventClassName, PixelmonBuffSettings.Feature setting) {
        this.eventClassName = eventClassName;
        this.setting = setting;
    }

    public String eventClassName() { return eventClassName; }

    public PixelmonBuffSettings.Feature setting() { return setting; }

    /** Feature for an exact native event class name, or null when this event is not ours. */
    public static PixelmonFeature of(Class<?> eventClass) {
        if (eventClass == null) return null;
        String name = eventClass.getName();
        for (PixelmonFeature feature : values()) {
            if (feature.eventClassName.equals(name)) return feature;
        }
        return null;
    }
}
