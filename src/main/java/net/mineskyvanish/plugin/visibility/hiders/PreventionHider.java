package net.mineskyvanish.plugin.visibility.hiders;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.utils.BukkitPlayerHidingUtil;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class PreventionHider extends PlayerHider implements Runnable {

    private volatile Object taskId = null;

    public PreventionHider(MineSkyVanish plugin) {
        super(plugin);
        if (!BukkitPlayerHidingUtil.isNewPlayerHidingAPISupported(plugin)) {
            taskId = plugin.getServer().getGlobalRegionScheduler()
                    .runAtFixedRate(plugin, task -> this.run(), 2L, 2L);
        }
    }

    /**
     * Aplicacao idempotente: o mapa interno pode divergir do cliente (respawn, troca de
     * mundo, troca de servidor, reload). O hide/show no cliente e SEMPRE reaplicado na
     * regiao do viewer, mesmo quando o mapa ja estava no estado desejado.
     */
    @Override
    public boolean setHidden(Player player, Player viewer, boolean hidden) {
        if (player == null || viewer == null) {
            return false;
        }
        super.setHidden(player, viewer, hidden);
        if (hidden) {
            BukkitPlayerHidingUtil.hidePlayer(player, viewer, plugin);
        } else {
            BukkitPlayerHidingUtil.showPlayer(player, viewer, plugin);
        }
        return true;
    }

    @Override
    public String getName() {
        return "Prevention";
    }

    @Override
    public void run() {
        if (BukkitPlayerHidingUtil.isNewPlayerHidingAPISupported(plugin)) {
            cancelLegacyTask();
            return;
        }
        for (Map.Entry<UUID, Set<UUID>> entry : snapshotEntries().entrySet()) {
            Player hidden = onlinePlayer(entry.getKey());
            if (hidden == null) {
                continue;
            }
            for (UUID viewerId : entry.getValue()) {
                Player viewer = onlinePlayer(viewerId);
                if (viewer == null) {
                    continue;
                }
                BukkitPlayerHidingUtil.hidePlayer(hidden, viewer, plugin);
            }
        }
    }

    @Override
    public void shutdown() {
        cancelLegacyTask();
        super.shutdown();
    }

    private void cancelLegacyTask() {
        Object current = this.taskId;
        if (current instanceof ScheduledTask scheduled) {
            scheduled.cancel();
        }
        this.taskId = null;
    }
}