package net.mineskyvanish.plugin.visibility;

import net.mineskyvanish.plugin.MineSkyVanish;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Action bar de vanish, Folia-safe.
 *
 * <p>Uma task por jogador no {@code EntityScheduler} da propria entidade. Nenhuma task
 * assincrona toca em {@link Player}; {@link #stopTask()} apenas cancela, nunca agenda.</p>
 */
public class ActionBarMgr {

    /** 40 ticks = 2s (mesmo intervalo do comportamento antigo de 2000ms). */
    private static final long PERIOD_TICKS = 40L;

    private final MineSkyVanish plugin;
    private final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();

    public ActionBarMgr(MineSkyVanish plugin) {
        this.plugin = plugin;
    }

    public void addActionBar(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (tasks.containsKey(uuid)) {
            return;
        }
        ScheduledTask task = player.getScheduler().runAtFixedRate(plugin, scheduled -> {
            Player online = Bukkit.getPlayer(uuid);
            if (online == null || !online.isOnline()
                    || !plugin.getSettings().getBoolean("MessageOptions.DisplayActionBar")) {
                scheduled.cancel();
                tasks.remove(uuid, scheduled);
                return;
            }
            try {
                sendActionBar(online, plugin.replacePlaceholders(plugin.getMessage("ActionBarMessage"), online));
            } catch (Exception e) {
                plugin.logException(e);
            }
        }, (Runnable) () -> tasks.remove(uuid), 1L, PERIOD_TICKS);
        if (task == null) {
            return;
        }
        ScheduledTask previous = tasks.putIfAbsent(uuid, task);
        if (previous != null) {
            task.cancel();
        }
    }

    public void removeActionBar(Player player) {
        if (player == null) {
            return;
        }
        cancel(tasks.remove(player.getUniqueId()));
    }

    /** Cancela todas as tasks. Seguro durante shutdown: nao agenda nada. */
    public void stopTask() {
        for (ScheduledTask task : tasks.values()) {
            cancel(task);
        }
        tasks.clear();
    }

    private void cancel(ScheduledTask task) {
        if (task == null) {
            return;
        }
        try {
            task.cancel();
        } catch (Throwable ignored) {
            // task ja finalizada/retired
        }
    }

    private void sendActionBar(Player player, String bar) {
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(bar));
    }
}
