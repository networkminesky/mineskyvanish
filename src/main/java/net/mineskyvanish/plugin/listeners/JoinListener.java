package net.mineskyvanish.plugin.listeners;

import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.features.Broadcast;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.EventExecutor;

public class JoinListener implements EventExecutor, Listener {

    private final MineSkyVanish plugin;

    public JoinListener(MineSkyVanish plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Listener l, Event event) {
        try {
            if (event instanceof PlayerJoinEvent) {
                PlayerJoinEvent e = (PlayerJoinEvent) event;
                final Player p = e.getPlayer();
                plugin.getVanishStateMgr().markOnline(p.getUniqueId());
                // hide others
                for (Player onlinePlayer : Bukkit.getOnlinePlayers())
                    if (plugin.getVanishStateMgr().isVanished(onlinePlayer.getUniqueId())
                            && !plugin.hasPermissionToSee(p, onlinePlayer))
                        plugin.getVisibilityChanger().getHider().setHidden(onlinePlayer, p, true);
                // vanished:
                if (locallyVanished(p)) {
                    // hide self
                    for (Player onlinePlayer : Bukkit.getOnlinePlayers())
                        if (!plugin.hasPermissionToSee(onlinePlayer, p))
                            plugin.getVisibilityChanger().getHider().setHidden(p, onlinePlayer, true);
                    // Join message
                    boolean networkSwitch = plugin.network() != null && plugin.network().consumeSwitch(p.getUniqueId());
                    if (plugin.getSettings().getBoolean("MessageOptions.HideRealJoinQuitMessages") || networkSwitch) {
                        e.setJoinMessage(null);
                        if (!networkSwitch) {
                            Broadcast.announceSilentJoin(p, plugin);
                        }
                    }
                    // reminding message
                    if (plugin.getSettings().getBoolean("MessageOptions.RemindVanishedOnJoin")) {
                        plugin.sendMessage(p, "RemindingMessage", p);
                    }
                    // re-add action bar
                    if (plugin.getActionBarMgr() != null && plugin.getSettings().getBoolean(
                            "MessageOptions.DisplayActionBar")) {
                        plugin.getActionBarMgr().addActionBar(p);
                    }
                    // sleep state
                    p.setSleepingIgnored(true);
                    plugin.getVisibilityChanger().refreshFlightLater(p, true);
                    // metadata
                    p.setMetadata("vanished", new FixedMetadataValue(plugin, true));
                } else {
                    // not vanished:
                    // metadata
                    p.removeMetadata("vanished", plugin);
                }
                // not necessarily vanished:
                // recreate files msg
                if ((p.hasPermission("mineskyvanish.recreatecfg") || p.hasPermission("mineskyvanish.recreatefiles"))
                        && (plugin.getConfigMgr().isSettingsUpdateRequired()
                        || plugin.getConfigMgr().isMessagesUpdateRequired())) {
                    String currentVersion = plugin.getDescription().getVersion();
                    boolean isDismissed =
                            plugin.getPlayerData().getBoolean("PlayerData." + p.getUniqueId() + ".dismissed."
                                    + currentVersion.replace(".", "_"), false);
                    if (!isDismissed)
                        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, (task) -> {
                            plugin.sendMessage(p, "RecreationRequiredMsg", p);
                        }, 1L);
                }
            }
        } catch (Exception er) {
            plugin.logException(er);
        }
    }

    private boolean locallyVanished(Player player) {
        Boolean known = plugin.network() == null ? null : plugin.network().knownState(player.getUniqueId());
        if (Boolean.FALSE.equals(known)) {
            return false;
        }
        if (Boolean.TRUE.equals(known)) {
            return player.hasPermission("mineskyvanish.use");
        }
        return plugin.getVanishStateMgr().isVanished(player.getUniqueId());
    }
}