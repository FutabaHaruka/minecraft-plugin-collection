package com.guild.bukkit.command;

import com.guild.bukkit.GuildChatRouter;
import com.guild.bukkit.GuildChatState;
import com.guild.bukkit.MessageService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /guildchat shortcut: sends a message or toggles normal guild chat. */
public final class GuildChatCommand implements CommandExecutor {
    private final GuildChatState state;
    private final GuildChatRouter router;
    private final MessageService messages;

    public GuildChatCommand(GuildChatState state, GuildChatRouter router, MessageService messages) {
        this.state = state;
        this.router = router;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) { messages.send(sender, "error.players-only"); return true; }
        Player player = (Player) sender;
        if (args.length == 0) {
            boolean enabled = state.toggleGuild(player.getUniqueId());
            messages.send(player, enabled ? "guild.chat-on" : "guild.chat-off");
            return true;
        }
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < args.length; index++) { if (index > 0) text.append(' '); text.append(args[index]); }
        router.send(player, text.toString(), false);
        return true;
    }
}
