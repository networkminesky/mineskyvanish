package net.mineskyvanish.plugin.commands.subcommands;

import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.commands.CommandAction;
import net.mineskyvanish.plugin.commands.SubCommand;
import net.mineskyvanish.plugin.network.VanishSync;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public class VanishedList extends SubCommand {

    public VanishedList(MineSkyVanish plugin) {
        super(plugin);
    }

    @Override
    public void execute(Command cmd, final CommandSender sender, final String[] args, String label) {
        if (!canDo(sender, CommandAction.VANISHED_LIST, true)) {
            return;
        }
        List<String> local = new ArrayList<>();
        for (UUID uuid : getOnlineVanishedPlayers()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                local.add(player.getName());
            }
        }
        local.sort(String.CASE_INSENSITIVE_ORDER);

        List<String> remote = new ArrayList<>();
        if (plugin.network() != null) {
            for (VanishSync.RemoteVanish entry : plugin.network().remoteVanished()) {
                remote.add(entry.name() + " &7(" + entry.server() + ")");
            }
        }

        String message = "&aNeste servidor: &f" + join(local)
                + "\n&aOutros servidores: &f" + join(remote);
        sender.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
    }

    private static String join(List<String> entries) {
        if (entries.isEmpty()) {
            return "nenhum";
        }
        entries.sort(Comparator.comparing(value -> ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', value)), String.CASE_INSENSITIVE_ORDER));
        return String.join("&a, &f", entries);
    }
}
