package net.mineskyvanish.plugin.visibility.hiders;

import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mantem, por UUID, quem deve ficar oculto de quem.
 *
 * <p>O estado real do cliente e o mapa abaixo; o data.yml pode divergir (respawn, troca de
 * mundo, reload, falha de I/O), por isso nenhuma operacao usa "containsKey + get" e toda
 * escrita usa {@link ConcurrentHashMap#computeIfAbsent} com keySets concorrentes. As chaves
 * sao UUID (nunca {@link Player}) para nao vazar instancias de conexoes antigas.</p>
 */
public abstract class PlayerHider implements Listener {

    protected final MineSkyVanish plugin;
    /** uuid do jogador oculto -> uuid dos viewers que nao podem ve-lo. */
    protected final Map<UUID, Set<UUID>> playerHiddenFromPlayersMap = new ConcurrentHashMap<>();
    /** nome em minusculo -> uuid, usado pelo filtro de tab-complete fora da regiao. */
    private final Map<String, UUID> hiddenNames = new ConcurrentHashMap<>();

    public PlayerHider(MineSkyVanish plugin) {
        this.plugin = plugin;
        this.plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public abstract String getName();

    public boolean isHidden(Player player, Player viewer) {
        if (player == null || viewer == null) {
            return false;
        }
        return isHidden(player.getUniqueId(), viewer.getUniqueId());
    }

    public boolean isHidden(UUID playerUUID, Player viewer) {
        if (playerUUID == null || viewer == null) {
            return false;
        }
        // O ProtocolLib chama isto da thread de rede; nao use Bukkit.getPlayer aqui.
        return isHidden(playerUUID, viewer.getUniqueId());
    }

    public boolean isHidden(String playerName, Player viewer) {
        if (playerName == null || viewer == null) {
            return false;
        }
        if (playerName.equalsIgnoreCase(viewer.getName())) {
            return false;
        }
        UUID playerUUID = hiddenNames.get(playerName.toLowerCase(Locale.ROOT));
        return playerUUID != null && isHidden(playerUUID, viewer.getUniqueId());
    }

    private boolean isHidden(UUID playerUUID, UUID viewerUUID) {
        if (playerUUID.equals(viewerUUID)) {
            return false;
        }
        Set<UUID> viewers = playerHiddenFromPlayersMap.get(playerUUID);
        return viewers != null && viewers.contains(viewerUUID);
    }

    /**
     * @return TRUE se a operacao alterou o estado do mapa; FALSE se nao alterou.
     *         O efeito no cliente NAO depende deste retorno.
     */
    public boolean setHidden(Player player, Player viewer, boolean hidden) {
        if (player == null || viewer == null) {
            return false;
        }
        UUID playerUUID = player.getUniqueId();
        UUID viewerUUID = viewer.getUniqueId();
        if (playerUUID.equals(viewerUUID)) {
            return false;
        }
        if (hidden) {
            Set<UUID> viewers = playerHiddenFromPlayersMap.computeIfAbsent(
                    playerUUID, ignored -> ConcurrentHashMap.newKeySet());
            boolean changed = viewers.add(viewerUUID);
            if (changed) {
                hiddenNames.putIfAbsent(player.getName().toLowerCase(Locale.ROOT), playerUUID);
            }
            return changed;
        }
        Set<UUID> viewers = playerHiddenFromPlayersMap.get(playerUUID);
        if (viewers == null) {
            return false;
        }
        return viewers.remove(viewerUUID);
    }

    /** TRUE se o jogador esta oculto para pelo menos um viewer. */
    public boolean hasHiddenEntries(UUID playerUUID) {
        if (playerUUID == null) {
            return false;
        }
        Set<UUID> viewers = playerHiddenFromPlayersMap.get(playerUUID);
        return viewers != null && !viewers.isEmpty();
    }

    /**
     * Snapshot das chaves (UUID), seguro para iterar de qualquer thread.
     */
    public Set<UUID> getHiddenPlayerKeys() {
        return Set.copyOf(playerHiddenFromPlayersMap.keySet());
    }

    /**
     * Remove todo o estado do jogador nos mapas. Deve ser chamado uma unica vez,
     * fora de iteracoes: no quit nao agendamos nada no Folia para evitar tasks no shutdown.
     */
    public void forget(UUID playerUUID, String playerName) {
        if (playerUUID == null) {
            return;
        }
        playerHiddenFromPlayersMap.remove(playerUUID);
        for (Set<UUID> viewers : playerHiddenFromPlayersMap.values()) {
            viewers.remove(playerUUID);
        }
        if (playerName != null) {
            hiddenNames.remove(playerName.toLowerCase(Locale.ROOT), playerUUID);
        } else {
            hiddenNames.entrySet().removeIf(entry -> playerUUID.equals(entry.getValue()));
        }
    }

    /**
     * Limpeza de shutdown/reload: apenas memoria, sem schedulers e sem tocar no cliente.
     */
    public void shutdown() {
        playerHiddenFromPlayersMap.clear();
        hiddenNames.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        final UUID uuid = player.getUniqueId();
        final String name = player.getName();
        // Limpeza direta: sem scheduler, para funcionar tambem durante shutdown/reload.
        forget(uuid, name);
    }

    /**
     * Retrato consistente das entradas para a task legada de re-hide (< 1.19).
     */
    protected Map<UUID, Set<UUID>> snapshotEntries() {
        Map<UUID, Set<UUID>> snapshot = new ConcurrentHashMap<>();
        for (Map.Entry<UUID, Set<UUID>> entry : playerHiddenFromPlayersMap.entrySet()) {
            snapshot.put(entry.getKey(), new HashSet<>(entry.getValue()));
        }
        return snapshot;
    }

    protected Player onlinePlayer(UUID uuid) {
        return uuid == null ? null : Bukkit.getPlayer(uuid);
    }
}
