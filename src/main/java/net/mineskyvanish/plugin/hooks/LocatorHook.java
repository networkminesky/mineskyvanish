package net.mineskyvanish.plugin.hooks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * Integração opcional com a Locator Bar. A classe da API só é carregada se o plugin
 * correspondente estiver habilitado e {@code Class.forName} encontrar a interface.
 */
public final class LocatorHook {

    private static final Candidate[] CANDIDATES = {
            new Candidate("AnarchyCore", "anarchy.minesky.core.api.locator.LocatorAPI"),
            new Candidate("MineSkyGameplay", "net.minesky.mineskygameplay.locatorapi.LocatorAPI"),
            new Candidate("MineSkyGameplay", "net.minesky.gameplay.api.locator.LocatorAPI")
    };

    private volatile boolean disabled;
    private volatile Object api;
    private volatile Method hideMethod;
    private volatile Method showMethod;

    public void hide(Player player) {
        invoke(true, player);
    }

    public void show(Player player) {
        invoke(false, player);
    }

    private void invoke(boolean hide, Player player) {
        if (player == null || disabled) {
            return;
        }
        try {
            if (api == null && !bind()) {
                return;
            }
            Method method = hide ? hideMethod : showMethod;
            if (api == null || method == null) {
                return;
            }
            method.invoke(api, player);
        } catch (Throwable ignored) {
            // Locator ausente ou incompatível: vanish segue sem a locator bar.
        }
    }

    private boolean bind() {
        if (disabled) {
            return false;
        }
        boolean sawEnabledPlugin = false;
        for (Candidate candidate : CANDIDATES) {
            Plugin hookPlugin = Bukkit.getPluginManager().getPlugin(candidate.pluginName());
            if (hookPlugin == null || !hookPlugin.isEnabled()) {
                continue;
            }
            sawEnabledPlugin = true;
            try {
                Class<?> type = Class.forName(candidate.apiClass(), true, hookPlugin.getClass().getClassLoader());
                Object instance = type.getMethod("get").invoke(null);
                if (instance == null) {
                    return false;
                }
                hideMethod = type.getMethod("hidePlayerGlobally", Player.class);
                showMethod = type.getMethod("showPlayerGlobally", Player.class);
                api = instance;
                return true;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Esta build do plugin não publica LocatorAPI; tenta o próximo candidato.
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (sawEnabledPlugin) {
            disabled = true;
        }
        return false;
    }

    private record Candidate(String pluginName, String apiClass) {
    }
}
