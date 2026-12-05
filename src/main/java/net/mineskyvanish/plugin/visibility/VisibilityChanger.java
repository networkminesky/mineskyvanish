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
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Creature;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;

import java.util.logging.Level;

public class VisibilityChanger {

    private final PlayerHider hider;
    private final MineSkyVanish plugin;
    private final FileConfiguration config;

    public VisibilityChanger(PlayerHider hider, MineSkyVanish plugin) {
        this.plugin = plugin;
        this.hider = hider;
        config = plugin.getSettings();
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

    public void hidePlayer(final Player player, final String hiderName, boolean silent) {
        try {
            Validation.checkNotNull("player cannot be null", player);
            if (plugin.getVanishStateMgr().isVanished(player.getUniqueId())) {
                plugin.log(Level.WARNING, "Failed to hide " + player.getName()
                        + " since that player is already invisible.");
                return;
            }
            // call event
            PlayerHideEvent e = new PlayerHideEvent(player, silent);
            plugin.getServer().getPluginManager().callEvent(e);
            if (e.isCancelled()) return;
            silent = e.isSilent();
            // state
            plugin.getVanishStateMgr().setVanishedState(player.getUniqueId(),
                    player.getName(), true, hiderName);
            // metadata
            player.setMetadata("vanished", new FixedMetadataValue(plugin, true));
            // hide
            for (Player onlinePlayer : Bukkit.getOnlinePlayers())
                if (!plugin.hasPermissionToSee(onlinePlayer, player))
                    plugin.getVisibilityChanger().getHider().setHidden(player, onlinePlayer, true);
            adjustFlight(player, true);
            // action bars
            if (plugin.getActionBarMgr() != null && config.getBoolean("MessageOptions.DisplayActionBar")) {
                plugin.getActionBarMgr().addActionBar(player);
            }
            // sleep state
            player.setSleepingIgnored(true);
            // chat message
            if (hiderName == null)
                plugin.sendMessage(player, "OnVanish", player);
            else
                plugin.sendMessage(player, "OnVanishCausedByOtherPlayer", player, hiderName);
            // stop player from being a mob target (Folia Compatible)
            if (config.getBoolean("InvisibilityFeatures.DisableMobTarget")) {
                player.getNearbyEntities(50.0, 50.0, 50.0).stream()
                        .filter(ent -> ent instanceof Creature)
                        .map(ent -> (Creature) ent)
                        .forEach(mob -> {
                            mob.getScheduler().run(plugin, task -> {
                                if (mob.getTarget() != null && player.getUniqueId().equals(mob.getTarget().getUniqueId())) {
                                    mob.setTarget(null);
                                }
                            }, null);
                        });
            }
            // call post event
            PostPlayerHideEvent e2 = new PostPlayerHideEvent(player, silent);
            plugin.getServer().getPluginManager().callEvent(e2);
        } catch (Exception e) {
            plugin.logException(e);
        }
    }

    public void showPlayer(final Player player, final String showerName, boolean silent) {
        try {
            Validation.checkNotNull("player cannot be null", player);
            if (!plugin.getVanishStateMgr().isVanished(player.getUniqueId())) {
                plugin.log(Level.WARNING,
                        "Failed to show " + player.getName() + " since that player is already visible.");
                return;
            }
            // call event
            PlayerShowEvent e = new PlayerShowEvent(player, silent);
            plugin.getServer().getPluginManager().callEvent(e);
            if (e.isCancelled()) return;
            silent = e.isSilent();
            // metadata
            player.removeMetadata("vanished", plugin);
            // show
            for (Player onlinePlayer : Bukkit.getOnlinePlayers())
                if (!plugin.hasPermissionToSee(onlinePlayer, player))
                    plugin.getVisibilityChanger().getHider().setHidden(player, onlinePlayer, false);
            // action bars
            if (plugin.getActionBarMgr() != null && config.getBoolean("MessageOptions.DisplayActionBar")) {
                plugin.getActionBarMgr().removeActionBar(player);
            }
            // sleep state
            player.setSleepingIgnored(false);
            // state
            plugin.getVanishStateMgr().setVanishedState(player.getUniqueId(),
                    player.getName(), false, showerName);
            // chat message
            if (showerName == null)
                plugin.sendMessage(player, "OnReappear", player);
            else
                plugin.sendMessage(player, "OnReappearCausedByOtherPlayer", player, showerName);
            adjustFlight(player, false);
            // call post event
            PostPlayerShowEvent e2 = new PostPlayerShowEvent(player, silent);
            plugin.getServer().getPluginManager().callEvent(e2);
        } catch (Exception e) {
            plugin.logException(e);
        }
    }

    public void adjustFlight(Player player, boolean vanished) {
        if (player == null || !player.isOnline() || !config.getBoolean("InvisibilityFeatures.Fly.Enable")) {
            return;
        }
        if (vanished) {
            player.setAllowFlight(true);
            if (player.getGameMode() != GameMode.SPECTATOR) {
                player.setFlying(true);
            }
            return;
        }
        if (config.getBoolean("InvisibilityFeatures.Fly.DisableOnReappear")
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
}
