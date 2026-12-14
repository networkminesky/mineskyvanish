package net.mineskyvanish.plugin.listeners;

import net.mineskyvanish.api.vanish.events.PostPlayerHideEvent;
import net.mineskyvanish.api.vanish.events.PostPlayerShowEvent;
import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.VanishPlayer;
import net.mineskyvanish.plugin.hooks.LocatorHook;
import net.mineskyvanish.plugin.features.Broadcast;
import net.mineskyvanish.plugin.utils.FoliaUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import net.kyori.adventure.text.Component; // Importação correta adicionada


public class GeneralListener implements Listener {

    private final MineSkyVanish plugin;

    private final LocatorHook locatorHook;

    public GeneralListener(MineSkyVanish plugin) {
        this.plugin = plugin;
        this.locatorHook = new LocatorHook();
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageByEntityEvent e) {
        try {
            if (!(e.getDamager() instanceof Player)) return;
            if (e.getEntity() == null) return;
            Player p = (Player) e.getDamager();
            if (plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
                if (plugin.getSettings().getBoolean("RestrictiveOptions.PreventHittingEntities")
                        && !p.hasPermission("mineskyvanish.damageentities") && !p.hasPermission("mineskyvanish.damage")) {
                    plugin.sendMessage(p, "EntityHitDenied", p);
                    e.setCancelled(true);
                }
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerDeath(PlayerDeathEvent e) {
        try {
            Player p = e.getEntity();
            if (plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
                String deathMessage = e.getDeathMessage();
                e.setDeathMessage(null);
                if (deathMessage != null)
                    Broadcast.announceSilentDeath(p, plugin, deathMessage);
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFoodLevelChange(FoodLevelChangeEvent e) {
        try {
            if (e.getEntity() instanceof Player && plugin.getSettings().getBoolean("InvisibilityFeatures.DisableHunger")) {
                Player p = (Player) e.getEntity();
                if (plugin.getVanishStateMgr().isVanished(p.getUniqueId())
                        && e.getFoodLevel() <= p.getFoodLevel())
                    e.setCancelled(true);
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent e) {
        try {
            if (!(e.getEntity() instanceof Player)) return;
            Player p = (Player) e.getEntity();
            if (!plugin.getSettings().getBoolean("InvisibilityFeatures.DisableDamage")) return;
            if (plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
                e.setCancelled(true);
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onTarget(EntityTargetEvent e) {
        try {
            if (!(e.getTarget() instanceof Player)) return;
            if (!plugin.getSettings().getBoolean("InvisibilityFeatures.DisableMobTarget")) return;
            Player p = (Player) e.getTarget();
            if (plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
                e.setCancelled(true);
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onItemPickUp(PlayerPickupItemEvent e) {
        try {
            VanishPlayer vanishPlayer = plugin.getVanishPlayer(e.getPlayer());
            if (vanishPlayer == null || !vanishPlayer.isOnlineVanished()) return;
            if (!vanishPlayer.hasItemPickUpsEnabled())
                e.setCancelled(true);
            if (plugin.getSettings().getBoolean("RestrictiveOptions.PreventModifyingOwnInventory")
                    && !e.getPlayer().hasPermission("mineskyvanish.modifyowninv")) {
                e.setCancelled(true);
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        try {
            Player p = e.getPlayer();
            if (!plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
                return;
            }
            // O respawn recria o tracker do cliente; reaplica o hide 1 tick depois.
            p.getScheduler().runDelayed(plugin,
                    task -> plugin.getVisibilityChanger().reapplyHidden(p), null, 1L);
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler
    public void onPlayerCropTrample(PlayerInteractEvent e) {
        try {
            if (!plugin.getVanishStateMgr().isVanished(e.getPlayer().getUniqueId())) return;
            if (e.getAction() != Action.PHYSICAL) return;
            if (e.getClickedBlock() != null && e.getClickedBlock().getType().toString().matches("SOIL|FARMLAND"))
                e.setCancelled(true);
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    @EventHandler
    public void onAdvancementDone(PlayerAdvancementDoneEvent e) {
        Player p = e.getPlayer();
        Component message = e.message();

        if (message == null) return;
        if (!plugin.getVanishStateMgr().isVanished(p.getUniqueId())) return;

        e.message(null);
        p.sendMessage(message);
    }

    @EventHandler
    public void onVanish(PostPlayerHideEvent e) {
        Player p = e.getPlayer();
        if (p == null) return;

        if (plugin.network() != null) {
            plugin.network().publish(p, true);
        }

        String msg = "§a[MSV] " + p.getName() + " ficou invisível.";
        locatorHook.hide(p);

        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            if (onlinePlayer.equals(p))
                continue;
            if (onlinePlayer.hasPermission("mineskyvanish.see"))
                FoliaUtil.runFor(onlinePlayer, plugin, () -> onlinePlayer.sendMessage(msg));
        }
    }

    @EventHandler
    public void onUnvanish(PostPlayerShowEvent e) {
        Player p = e.getPlayer();
        if (p == null) return;

        locatorHook.show(p);

        if (plugin.network() != null) {
            plugin.network().publish(p, false);
        }

        String msg = "§a[MSV] " + p.getName() + " reapareceu.";

        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            if (onlinePlayer.equals(p))
                continue;
            if (onlinePlayer.hasPermission("mineskyvanish.see"))
                FoliaUtil.runFor(onlinePlayer, plugin, () -> onlinePlayer.sendMessage(msg));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (plugin.network() != null) {
            plugin.network().requestConfirmation(event.getPlayer());
        }
    }
}