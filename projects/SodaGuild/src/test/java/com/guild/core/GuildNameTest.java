package com.guild.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class GuildNameTest {
    @Test
    public void normalizesNfkcWhitespaceAndLookupKey() {
        GuildName name = new GuildName("  Ｇｕｉｌｄ    Name  ");

        assertEquals("Guild Name", name.getDisplay());
        assertEquals("Guild Name", name.getPlain());
        assertEquals("guild name", name.getNormalized());
    }

    @Test
    public void excludesColorsFromLookupAndVisibleLength() {
        GuildName name = new GuildName("&A猫😀");

        assertEquals("猫😀", name.getPlain());
        assertEquals("猫😀", name.getNormalized());
        assertEquals("\u00a7a猫😀", name.toLegacyText());
    }

    @Test(expected = NameValidationException.class)
    public void rejectsFormattingOnlyName() {
        new GuildName("&a&r");
    }

    @Test(expected = NameValidationException.class)
    public void rejectsControlCharacters() {
        new GuildName("Guild\nName");
    }
}
