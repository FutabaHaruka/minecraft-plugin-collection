package com.guild.bukkit.gui;

import com.guild.bukkit.GuildAuthorizer;
import com.guild.bukkit.MessageService;
import com.guild.bukkit.service.AsyncGuildOperations;
import com.guild.bukkit.service.BukkitGuildService;
import com.guild.bukkit.service.GuildServiceException;
import com.guild.bukkit.service.GuildView;
import com.guild.core.GuildPermissionKey;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Shared typed player entry points used by both {@code /sodaguild} text commands
 * and the player inventory panel, so the two surfaces cannot drift apart or
 * dispatch command strings at each other.
 *
 * <p>Every method runs on the Bukkit primary thread and delegates writes to the
 * same {@link AsyncGuildOperations} writer as the command surface.</p>
 */
public final class GuildPlayerRequests {
    private final BukkitGuildService service;
    private final AsyncGuildOperations operations;
    private final GuildAuthorizer authorizer;
    private final MessageService messages;

    public GuildPlayerRequests(BukkitGuildService service, AsyncGuildOperations operations,
                               GuildAuthorizer authorizer, MessageService messages) {
        this.service = service;
        this.operations = operations;
        this.authorizer = authorizer;
        this.messages = messages;
    }

    /**
     * Joins a public guild immediately, or files a join request for a private one
     * and notifies every online member allowed to invite. {@code onJoined} runs on
     * the primary thread only after a committed public join.
     */
    public void joinOrRequest(final Player player, final GuildView guild, final Consumer<GuildView> onJoined) {
        if (guild == null) {
            messages.send(player, "error.not-found");
            return;
        }
        if (!guild.isPublicGuild()) {
            service.requestJoin(player.getUniqueId(), guild.getId());
            messages.send(player, "guild.request-sent", guild.getName());
            notifyManagers(guild, player);
            return;
        }
        final long guildId = guild.getId();
        operations.join(player.getUniqueId(), guildId, true).whenComplete((ignored, failure) -> {
            if (!operations.isRunningOnPrimaryThread() || !player.isOnline()) return;
            if (failure != null) {
                reportFailure(player, failure);
                return;
            }
            GuildView joined = service.findByMember(player.getUniqueId()).orElse(null);
            messages.send(player, "guild.joined", joined == null ? guild.getName() : joined.getName());
            if (onJoined != null) onJoined.accept(joined);
        });
    }

    /** Tells every online member that may invite about a new join request. */
    public void notifyManagers(GuildView guild, Player applicant) {
        for (GuildView.MemberView member : guild.getMembers()) {
            Player online = Bukkit.getPlayer(member.getPlayerId());
            if (online != null && online.isOnline()
                    && authorizer.can(online, guild.getId(), GuildPermissionKey.INVITE)) {
                messages.send(online, "guild.request-received", applicant.getName(), guild.getName());
            }
        }
    }

    /** Reports a failed asynchronous operation on the primary thread. */
    public void reportFailure(Player player, Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof GuildServiceException || cause instanceof IllegalArgumentException) {
            player.sendMessage(messages.get("prefix") + ChatColor.RED + cause.getMessage());
            return;
        }
        messages.send(player, "error.storage");
    }
}
