package net.mineskyvanish.plugin.utils;

import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public class BukkitPlayerHidingUtil {

    private BukkitPlayerHidingUtil() {
    }

    public static void hidePlayer(Player player, Player viewer, MineSkyVanish plugin) {
        runOnViewer(viewer, plugin, () -> {
            if (!viewer.isOnline() || !player.isOnline()) {
                return;
            }
            if (isNewPlayerHidingAPISupported(plugin))
                viewer.hidePlayer(plugin, player);
            else
                //noinspection deprecation
                viewer.hidePlayer(player);
        });
    }

    public static void showPlayer(Player player, Player viewer, MineSkyVanish plugin) {
        runOnViewer(viewer, plugin, () -> {
            if (!viewer.isOnline() || !player.isOnline()) {
                return;
            }
            if (isNewPlayerHidingAPISupported(plugin))
                viewer.showPlayer(plugin, player);
            else
                //noinspection deprecation
                viewer.showPlayer(player);
        });
    }

    private static void runOnViewer(Player viewer, MineSkyVanish plugin, Runnable action) {
        if (viewer == null || !viewer.isOnline()) {
            return;
        }
        try {
            if (Bukkit.isOwnedByCurrentRegion(viewer)) {
                action.run();
                return;
            }
        } catch (Throwable ignored) {
            action.run();
            return;
        }
        viewer.getScheduler().run(plugin, task -> action.run(), null);
    }

    public static boolean isNewPlayerHidingAPISupported(MineSkyVanish plugin) {
        return plugin.getVersionUtil().isOneDotXOrHigher(19);
    }
}
