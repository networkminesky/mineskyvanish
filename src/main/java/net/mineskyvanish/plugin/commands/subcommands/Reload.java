package net.mineskyvanish.plugin.commands.subcommands;

import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.commands.CommandAction;
import net.mineskyvanish.plugin.commands.SubCommand;
import net.mineskyvanish.plugin.utils.FoliaUtil;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class Reload extends SubCommand {

    public Reload(MineSkyVanish plugin) {
        super(plugin);
    }

    @Override
    public void execute(Command cmd, CommandSender p, String[] args, String label) {
        if (!canDo(p, CommandAction.RELOAD, true)) {
            return;
        }
        // Reload fora da thread de regiao do jogador: global region scheduler.
        plugin.getServer().getGlobalRegionScheduler().run(plugin, task -> {
            long before = System.currentTimeMillis();
            plugin.reload();
            long elapsed = System.currentTimeMillis() - before;

            Runnable feedback = () -> {
                if (!plugin.getServer().getPluginManager().isPluginEnabled(plugin)) {
                    p.sendMessage(ChatColor.RED +
                            "Failed to reload MineSkyVanish since it failed to restart itself. " +
                            "More information is in the console. (" + elapsed + "ms)");
                    return;
                }
                String message = plugin.getMessage("PluginReloaded");
                if (message == null) {
                    message = "Plugin reloaded em %time%ms.";
                }
                plugin.sendMessage(p, message.replace("%time%", String.valueOf(elapsed)), p);
            };
            if (p instanceof Player player) {
                FoliaUtil.runFor(player, plugin, feedback);
            } else {
                feedback.run();
            }
        });
    }
}
