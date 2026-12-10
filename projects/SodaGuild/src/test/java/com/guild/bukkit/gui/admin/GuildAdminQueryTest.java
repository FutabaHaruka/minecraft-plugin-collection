package com.guild.bukkit.gui.admin;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Paging arithmetic and selection bounds for the admin guild list.
 *
 * <p>The list is server-wide and therefore includes non-public guilds, so the only
 * behaviours worth pinning down here are the page maths (a bad page must never throw
 * or hide items) and the delta clamping that keeps experience non-negative. Selection
 * itself is exercised through the plain paging helpers because a {@code GuildView} can
 * only be built from a committed aggregate.</p>
 */
public class GuildAdminQueryTest {

    @Test
    public void pageCountAlwaysReportsAtLeastOnePage() {
        assertEquals(1, GuildAdminQuery.pageCount(0, 45));
        assertEquals(1, GuildAdminQuery.pageCount(1, 45));
        assertEquals(1, GuildAdminQuery.pageCount(45, 45));
        assertEquals(2, GuildAdminQuery.pageCount(46, 45));
        assertEquals(3, GuildAdminQuery.pageCount(91, 45));
    }

    @Test
    public void pageCountToleratesAnInvalidPageSize() {
        assertEquals(1, GuildAdminQuery.pageCount(10, 0));
        assertEquals(1, GuildAdminQuery.pageCount(10, -5));
    }

    @Test
    public void clampKeepsThePageInsideTheAvailableRange() {
        assertEquals(0, GuildAdminQuery.clamp(-1, 3));
        assertEquals(0, GuildAdminQuery.clamp(0, 3));
        assertEquals(2, GuildAdminQuery.clamp(2, 3));
        assertEquals(2, GuildAdminQuery.clamp(9, 3));
        assertEquals(0, GuildAdminQuery.clamp(0, 0));
    }

    @Test
    public void sliceReturnsOnlyTheRequestedWindow() {
        List<String> items = items(100);
        List<String> first = GuildAdminQuery.slice(items, 0, 45);
        assertEquals(45, first.size());
        assertEquals("0", first.get(0));
        assertEquals("44", first.get(44));

        List<String> third = GuildAdminQuery.slice(items, 2, 45);
        assertEquals(10, third.size());
        assertEquals("90", third.get(0));
        assertEquals("99", third.get(9));
    }

    @Test
    public void sliceBeyondTheEndIsEmptyAndNeverThrows() {
        List<String> items = items(10);
        assertTrue(GuildAdminQuery.slice(items, 5, 45).isEmpty());
        assertTrue(GuildAdminQuery.slice(Collections.<String>emptyList(), 0, 45).isEmpty());
        assertTrue(GuildAdminQuery.slice(null, 0, 45).isEmpty());
    }

    @Test
    public void sliceRejectsAnInvalidWindow() {
        List<String> items = items(10);
        assertTrue(GuildAdminQuery.slice(items, -1, 45).isEmpty());
        assertTrue(GuildAdminQuery.slice(items, 0, 0).isEmpty());
    }

    private static List<String> items(int count) {
        List<String> values = new ArrayList<String>(count);
        for (int index = 0; index < count; index++) {
            values.add(Integer.toString(index));
        }
        return values;
    }
}
