package net.mineskyvanish.plugin.visibility;

import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.logging.Level;

/**
 * Server-list vanish usando apenas {@code PaperServerListPingEvent}.
 *
 * <p>O caminho via ProtocolLib foi removido: ProtocolLib nao e compativel com Folia e o
 * evento do Paper esta sempre disponivel nos servidores suportados.</p>
 */
public final class ServerListPacketListener {

    private ServerListPacketListener() {
    }

    public static void register(MineSkyVanish plugin) {
        plugin.getLogger().log(Level.INFO, "Hooked into PaperSpigot for server list vanish support");
        plugin.getServer().getPluginManager().registerEvents(new PaperServerPingListener(plugin), plugin);
    }

    public static boolean isEnabled(MineSkyVanish plugin) {
        final FileConfiguration config = plugin.getSettings();
        return config.getBoolean("ExternalInvisibility.ServerList.AdjustAmountOfOnlinePlayers")
                || config.getBoolean("ExternalInvisibility.ServerList.AdjustListOfLoggedInPlayers");
    }
}