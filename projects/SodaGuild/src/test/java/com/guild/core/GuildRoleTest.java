package com.guild.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GuildRoleTest {
    @Test
    public void mapsLegacyValuesAndOrdersRoles() {
        assertEquals(GuildRole.OWNER, GuildRole.fromLegacyRole(3));
        assertEquals(GuildRole.DEPUTY, GuildRole.fromLegacyRole(2));
        assertEquals(GuildRole.ADMIN, GuildRole.fromLegacyRole(1));
        assertEquals(GuildRole.MEMBER, GuildRole.fromLegacyRole(0));
        assertTrue(GuildRole.OWNER.isAtLeast(GuildRole.DEPUTY));
        assertTrue(GuildRole.DEPUTY.canManage(GuildRole.ADMIN));
        assertFalse(GuildRole.ADMIN.canManage(GuildRole.ADMIN));
    }

    @Test
    public void suppliesPermissionDefaults() {
        assertEquals(GuildRole.OWNER, GuildPermissionKey.RENAME.getDefaultMinimumRole());
        assertEquals(GuildRole.ADMIN, GuildPermissionKey.TITLE_EDIT.getDefaultMinimumRole());
        assertEquals(GuildRole.DEPUTY, GuildPermissionKey.MEMBER_MANAGE.getDefaultMinimumRole());
        assertTrue(GuildPermissionKey.TITLE_EDIT.isGrantedTo(GuildRole.ADMIN));
        assertFalse(GuildPermissionKey.ADMIN.isGrantedTo(GuildRole.DEPUTY));
    }

    @Test
    public void invitationAndKickInheritMemberManagementUntilExplicitlyConfigured() {
        GuildPermissionSet permissions = GuildPermissionSet.defaults();
        permissions.setMinimumRole(GuildPermissionKey.MEMBER_MANAGE, GuildRole.OWNER);
        assertFalse(permissions.isAllowed(GuildRole.DEPUTY, GuildPermissionKey.INVITE));
        assertFalse(permissions.isAllowed(GuildRole.DEPUTY, GuildPermissionKey.KICK));
        assertFalse(permissions.asMap().containsKey(GuildPermissionKey.INVITE));
        assertFalse(permissions.asMap().containsKey(GuildPermissionKey.KICK));

        permissions.setMinimumRole(GuildPermissionKey.INVITE, GuildRole.ADMIN);
        GuildPermissionSet reloaded = new GuildPermissionSet(permissions.asMap());
        assertTrue(reloaded.isAllowed(GuildRole.ADMIN, GuildPermissionKey.INVITE));
        assertFalse(reloaded.isAllowed(GuildRole.ADMIN, GuildPermissionKey.KICK));
        assertFalse(reloaded.isAllowed(GuildRole.ADMIN, GuildPermissionKey.MEMBER_MANAGE));

        reloaded.setMinimumRole(GuildPermissionKey.MEMBER_MANAGE, GuildRole.MEMBER);
        assertTrue(reloaded.isAllowed(GuildRole.MEMBER, GuildPermissionKey.KICK));
        assertFalse(reloaded.isAllowed(GuildRole.MEMBER, GuildPermissionKey.INVITE));
    }
}
