package net.mineskyvanish.plugin.visibility;

import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.api.vanish.events.PlayerHideEvent;
import net.mineskyvanish.api.vanish.events.PlayerShowEvent;
import net.mineskyvanish.api.vanish.events.PostPlayerHideEvent;
import net.mineskyvanish.api.vanish.events.PostPlayerShowEvent;
import net.mineskyvanish.plugin.utils.Validation;
import net.mineskyvanish.plugin.visibility.hiders.PlayerHider;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Creature;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;

import java.util.UUID;

public class VisibilityChanger {

    private final PlayerHider hider;
    private final MineSkyVanish plugin;

    public VisibilityChanger(PlayerHider hider, MineSkyVanish plugin) {
        this.plugin = plugin;
        this.hider = hider;
    }

    public void hidePlayer(Player player) {
        hidePlayer(player, null, false);
    }

    public void showPlayer(Player player) {
        showPlayer(player, null, false);
    }

    public void hidePlayer(Player player, String hiderName) {
        hidePlayer(player, hiderName, false);
    }

    public void showPlayer(Player player, String hiderName) {
        showPlayer(player, hiderName, false);
    }

    /**
     * Aplica o vanish. Efeitos de transicao (eventos, mensagens, action bar, voo) rodam
     * apenas quando o jogador ainda nao estava vanished; o hide no cliente e SEMPRE
     * reaplicado (idempotente) para curar divergencias entre o data.yml e o cliente.
     */
    public void hidePlayer(final Player player, final String hiderName, boolean silent) {
        try {
            Validation.checkNotNull("player cannot be null", player);
            final UUID uuid = player.getUniqueId();
            final boolean wasVanished = plugin.getVanishStateMgr().isVanished(uuid);

            if (!wasVanished) {
                PlayerHideEvent e = new PlayerHideEvent(player, silent);
                plugin.getServer().getPluginManager().callEvent(e);
                if (e.isCancelled()) {
                    return;
                }
                silent = e.isSilent();
                plugin.getVanishStateMgr().setVanishedState(uuid, player.getName(), true, hiderName);
                if (!plugin.getVanishStateMgr().isVanished(uuid)) {
                    // PlayerVanishStateChangeEvent cancelado: nao altera o cliente.
                    return;
                }
                player.setMetadata("vanished", new FixedMetadataValue(plugin, true));
                adjustFlight(player, true);
                if (plugin.getActionBarMgr() != null && plugin.getSettings().getBoolean("MessageOptions.DisplayActionBar")) {
                    plugin.getActionBarMgr().addActionBar(player);
                }
                player.setSleepingIgnored(true);
                if (hiderName == null) {
                    plugin.sendMessage(player, "OnVanish", player);
                } else {
                    plugin.sendMessage(player, "OnVanishCausedByOtherPlayer", player, hiderName);
                }
                clearMobTargets(player);
            }

            // Sempre: garante o hide em cada viewer, na regiao do viewer.
            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                if (onlinePlayer.getUniqueId().equals(uuid)) {
                    continue;
                }
                if (!plugin.hasPermissionToSee(onlinePlayer, player)) {
                    hider.setHidden(player, onlinePlayer, true);
                }
            }

            if (!wasVanished) {
                PostPlayerHideEvent e2 = new PostPlayerHideEvent(player, silent);
                plugin.getServer().getPluginManager().callEvent(e2);
            }
        } catch (Exception e) {
            plugin.logException(e);
        }
    }

    /**
     * Remove o vanish.
     *
     * <p>Ordem obrigatoria: o estado em memoria (VanishStateMgr) e limpo ANTES de qualquer
     * {@code viewer.showPlayer} e ANTES de {@link PlayerShowEvent}, para que integracoes
     * (ex.: AnarchyTags) leiam {@code isVanished() == false}. O cleanup do {@link PlayerHider}
     * tambem roda nesse ponto, entao um data.yml divergente nao bloqueia mais a reexibicao.</p>
     */
    public void showPlayer(final Player player, final String showerName, boolean silent) {
        try {
            Validation.checkNotNull("player cannot be null", player);
            final UUID uuid = player.getUniqueId();
            final boolean wasVanished = plugin.getVanishStateMgr().isVanished(uuid);

            // 1) estado em memoria/cache primeiro
            if (wasVanished) {
                plugin.getVanishStateMgr().setVanishedState(uuid, player.getName(), false, showerName);
                if (plugin.getVanishStateMgr().isVanished(uuid)) {
                    // PlayerVanishStateChangeEvent cancelado: mantem tudo como estava.
                    return;
                }
            }
            player.removeMetadata("vanished", plugin);
            if (plugin.getActionBarMgr() != null && plugin.getSettings().getBoolean("MessageOptions.DisplayActionBar")) {
                plugin.getActionBarMgr().removeActionBar(player);
            }
            player.setSleepingIgnored(false);

            // 2) pre-evento (cancellable) - o estado ja esta false aqui
            PlayerShowEvent e = new PlayerShowEvent(player, silent);
            plugin.getServer().getPluginManager().callEvent(e);
            if (e.isCancelled()) {
                if (wasVanished) {
                    plugin.getVanishStateMgr().setVanishedState(uuid, player.getName(), true, showerName);
                    if (plugin.getVanishStateMgr().isVanished(uuid)) {
                        player.setMetadata("vanished", new FixedMetadataValue(plugin, true));
                    }
                }
                return;
            }
            silent = e.isSilent();

            // 3) PreventionHider + showPlayer em cada regiao de viewer (idempotente)
            for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                if (onlinePlayer.getUniqueId().equals(uuid)) {
                    continue;
                }
                if (!plugin.hasPermissionToSee(onlinePlayer, player)) {
                    hider.setHidden(player, onlinePlayer, false);
                }
            }

            adjustFlight(player, false);

            if (wasVanished) {
                if (showerName == null) {
                    plugin.sendMessage(player, "OnReappear", player);
                } else {
                    plugin.sendMessage(player, "OnReappearCausedByOtherPlayer", player, showerName);
                }
                PostPlayerShowEvent e2 = new PostPlayerShowEvent(player, silent);
                plugin.getServer().getPluginManager().callEvent(e2);
            }
        } catch (Exception e) {
            plugin.logException(e);
        }
    }

    /**
     * Reaplica a ocultacao para um jogador que continua vanished. Usado apos respawn,
     * troca de mundo e em PlayerTrackEntityEvent, quando o cliente recria o tracker.
     */
    public void reapplyHidden(final Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!plugin.getVanishStateMgr().isVanished(player.getUniqueId())) {
            return;
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.getUniqueId().equals(player.getUniqueId())) {
                continue;
            }
            if (plugin.hasPermissionToSee(viewer, player)) {
                continue;
            }
            hider.setHidden(player, viewer, true);
        }
    }

    /** TRUE se ainda existe algum viewer com o jogador oculto no cache. */
    public boolean hasHiddenState(Player player) {
        return player != null && hider.hasHiddenEntries(player.getUniqueId());
    }

    public void adjustFlight(Player player, boolean vanished) {
        if (player == null || !player.isOnline() || !plugin.getSettings().getBoolean("InvisibilityFeatures.Fly.Enable")) {
            return;
        }
        if (vanished) {
            player.setAllowFlight(true);
            if (player.getGameMode() != GameMode.SPECTATOR) {
                player.setFlying(true);
            }
            return;
        }
        if (plugin.getSettings().getBoolean("InvisibilityFeatures.Fly.DisableOnReappear")
                && !player.hasPermission("mineskyvanish.keepfly")
                && (player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE)) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }
    }

    public void refreshFlightLater(Player player, boolean vanished) {
        if (player == null || !player.isOnline()) {
            return;
        }
        player.getScheduler().runDelayed(plugin, task -> {
            if (!player.isOnline() || plugin.getVanishStateMgr().isVanished(player.getUniqueId()) != vanished) {
                return;
            }
            adjustFlight(player, vanished);
        }, null, 2L);
    }

    public PlayerHider getHider() {
        return hider;
    }

    private void clearMobTargets(Player player) {
        if (!plugin.getSettings().getBoolean("InvisibilityFeatures.DisableMobTarget")) {
            return;
        }
        player.getNearbyEntities(50.0, 50.0, 50.0).stream()
                .filter(entity -> entity instanceof Creature)
                .map(entity -> (Creature) entity)
                .forEach(mob -> mob.getScheduler().run(plugin, task -> {
                    if (mob.getTarget() != null && player.getUniqueId().equals(mob.getTarget().getUniqueId())) {
                        mob.setTarget(null);
                    }
                }, null));
    }
}
