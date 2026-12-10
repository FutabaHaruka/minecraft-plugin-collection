package com.guild.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LegacyColorCodecTest {
    @Test
    public void normalizesTranslatesAndStripsValidCodes() {
        assertEquals("&aHello &lWorld&r", LegacyColorCodec.normalize("&AHello &LWorld&R"));
        assertEquals("Hello World", LegacyColorCodec.strip("&AHello &LWorld&R"));
        assertEquals("\u00a7aHello \u00a7lWorld\u00a7r", LegacyColorCodec.translate("&AHello &LWorld&R"));
    }

    @Test
    public void countsVisibleUnicodeCodePoints() {
        assertEquals(2, LegacyColorCodec.visibleLength("&a猫😀"));
    }

    @Test
    public void rejectsUnsafeOrInvalidFormatting() {
        assertFalse(LegacyColorCodec.isValid("\u00a7aHello"));
        assertFalse(LegacyColorCodec.isValid("&gHello"));
        assertFalse(LegacyColorCodec.isValid("Hello&"));
        assertFalse(LegacyColorCodec.isValid("Hello\nWorld"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void validatesBeforeStrip() {
        LegacyColorCodec.strip("&xNope");
    }
}
