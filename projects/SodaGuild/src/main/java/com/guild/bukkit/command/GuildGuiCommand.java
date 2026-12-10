package com.guild.bukkit.command;

import com.guild.bukkit.MessageService;
import com.guild.bukkit.gui.GuildGuiController;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /guildgui shortcut for the typed player inventory UI. */
public final class GuildGuiCommand implements CommandExecutor {
    private final GuildGuiController gui;
    private final MessageService messages;

    public GuildGuiCommand(GuildGuiController gui, MessageService messages) {
        this.gui = gui;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) { messages.send(sender, "error.players-only"); return true; }
        Player player = (Player) sender;
        if (args.length == 0) {
            gui.openMain(player);
        } else if (args.length == 1 && "bank".equalsIgnoreCase(args[0])) {
            gui.openBank(player);
        } else if (args.length == 1 && "activity".equalsIgnoreCase(args[0])) {
            gui.openActivity(player);
        } else {
            messages.send(player, "error.usage", "/guildgui [bank|activity]");
        }
        return true;
    }
}
