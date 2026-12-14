package net.mineskyvanish.plugin.utils;

import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Utilitario de Folia: executa uma acao na regiao dona do jogador.
 *
 * <p>Use sempre que um listener/loop precisar tocar em um {@link Player} que pode
 * pertencer a outra regiao (broadcast de mensagens, hooks, etc.). Se ja estivermos
 * na regiao dona a acao roda inline; caso contrario vai para o EntityScheduler.</p>
 */
public final class FoliaUtil {

    private FoliaUtil() {
    }

    public static void runFor(Player player, MineSkyVanish plugin, Runnable action) {
        if (player == null || action == null || !player.isOnline()) {
            return;
        }
        try {
            if (Bukkit.isOwnedByCurrentRegion(player)) {
                action.run();
                return;
            }
        } catch (Throwable legacyServer) {
            // API de regioes indisponivel: executa no thread atual.
            action.run();
            return;
        }
        player.getScheduler().run(plugin, task -> {
            if (player.isOnline()) {
                action.run();
            }
        }, null);
    }
}
