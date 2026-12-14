package net.mineskyvanish.plugin.hooks;

import com.earth2me.essentials.Essentials;
import com.earth2me.essentials.User;
import net.mineskyvanish.api.vanish.events.PlayerHideEvent;
import net.mineskyvanish.api.vanish.events.PostPlayerShowEvent;
import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.plugin.commands.CommandAction;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Integracao com Essentials.
 *
 * <p>Sem task global forcando {@code setHidden(true)} (A11): o loop antigo sobrescrevia o
 * vanish do Essentials e tocava em jogadores de todas as regioes. Agora apenas reagimos a
 * eventos do proprio jogador e nunca "desfazemos" um hidden/vanish que nao criamos.</p>
 */
public class EssentialsHook extends PluginHook {

    private final Set<UUID> preVanishHiddenPlayers = ConcurrentHashMap.newKeySet();
    private Essentials essentials;

    public EssentialsHook(MineSkyVanish mineSkyVanish) {
        super(mineSkyVanish);
    }

    @Override
    public void onPluginEnable(Plugin plugin) {
        essentials = (Essentials) plugin;
    }

    @Override
    public void onPluginDisable(Plugin plugin) {
        essentials = null;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onJoin(PlayerJoinEvent e) {
        if (essentials == null) {
            return;
        }
        User user = essentials.getUser(e.getPlayer());
        if (user == null) {
            return;
        }
        // Nao chama setHidden(false): isso apagava o vanish nativo do Essentials de outros
        // membros da staff. So garante o hidden quando o MSV diz que o jogador esta vanished.
        if (mineSkyVanish.getVanishStateMgr().isVanished(e.getPlayer().getUniqueId()) && !user.isHidden()) {
            user.setHidden(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVanish(PlayerHideEvent e) {
        if (essentials == null) {
            return;
        }
        User user = essentials.getUser(e.getPlayer());
        if (user == null) {
            return;
        }
        if (user.isVanished()) {
            user.setVanished(false);
        }
        preVanishHiddenPlayers.remove(e.getPlayer().getUniqueId());
        user.setHidden(true);
    }

    @EventHandler
    public void onReappear(PostPlayerShowEvent e) {
        if (essentials == null) {
            return;
        }
        User user = essentials.getUser(e.getPlayer());
        if (user == null) {
            return;
        }
        user.setHidden(false);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent e) {
        if (essentials == null) {
            return;
        }
        if (!CommandAction.VANISH_SELF.checkPermission(e.getPlayer(), mineSkyVanish)) {
            return;
        }
        if (mineSkyVanish.getVanishStateMgr().isVanished(e.getPlayer().getUniqueId())) {
            return;
        }
        String command = e.getMessage().toLowerCase(Locale.ENGLISH).split(" ")[0].replace("/", "")
                .toLowerCase(Locale.ENGLISH);
        if (command.split(":").length > 1) {
            command = command.split(":")[1];
        }
        if (command.equals("mineskyvanish") || command.equals("msv")
                || command.equals("v") || command.equals("vanish")) {
            final User user = essentials.getUser(e.getPlayer());
            if (user == null || !user.isAfk()) {
                return;
            }
            user.setHidden(true);
            preVanishHiddenPlayers.add(e.getPlayer().getUniqueId());
            Runnable delayedTask = () -> {
                if (preVanishHiddenPlayers.remove(e.getPlayer().getUniqueId())) {
                    user.setHidden(false);
                }
            };
            mineSkyVanish.getServer().getGlobalRegionScheduler()
                    .runDelayed(mineSkyVanish, task -> delayedTask.run(), 1L);
        }
    }
}