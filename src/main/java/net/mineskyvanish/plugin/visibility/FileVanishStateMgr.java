package net.mineskyvanish.plugin.visibility;

import net.mineskyvanish.api.vanish.events.PlayerVanishStateChangeEvent;
import net.mineskyvanish.plugin.MineSkyVanish;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Estado de vanish com cache O(1) em memoria.
 *
 * <p>{@code isVanished} e um lookup em {@link ConcurrentHashMap.KeySetView}; nenhum
 * {@code getStringList}/{@code UUID.fromString} roda em hot path (move, track, ping, etc.).</p>
 *
 * <p>Escrita do {@code data.yml} e assincrona, com debounce de 1s e protegida por
 * {@code ioLock}. {@link #flushSync()} grava imediatamente e e chamado no disable e
 * antes de qualquer reload que releia o arquivo.</p>
 */
public class FileVanishStateMgr extends VanishStateMgr {

    private static final long SAVE_DEBOUNCE_MS = 1000L;

    private final MineSkyVanish plugin;
    /** Fonte de verdade em memoria (thread-safe). */
    private final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
    /** UUIDs online (mantido por Join/Quit), para nao chamar Bukkit.getPlayer na thread de ping. */
    private final Set<UUID> onlinePlayers = ConcurrentHashMap.newKeySet();
    /** Nome conhecido por UUID (para /av off <nome> e mensagens), sem ler YAML em hot path. */
    private final Map<UUID, String> knownNames = new ConcurrentHashMap<>();
    private final AtomicBoolean saveQueued = new AtomicBoolean(false);
    private final Set<String> invalidEntriesLogged = ConcurrentHashMap.newKeySet();
    private volatile ScheduledTask pendingSave;
    private volatile boolean shuttingDown;

    public FileVanishStateMgr(MineSkyVanish plugin) {
        super(plugin);
        this.plugin = plugin;
        loadCache();
        for (Player online : Bukkit.getOnlinePlayers()) {
            onlinePlayers.add(online.getUniqueId());
        }
    }

    private void loadCache() {
        List<String> stored = plugin.getPlayerData().getStringList("InvisiblePlayers");
        for (String raw : stored) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                UUID uuid = UUID.fromString(raw.trim());
                vanishedPlayers.add(uuid);
                String name = plugin.getPlayerData().getString("PlayerData." + uuid + ".information.name");
                if (name != null && !name.isBlank()) {
                    knownNames.put(uuid, name);
                }
            } catch (IllegalArgumentException e) {
                if (invalidEntriesLogged.add(raw)) {
                    plugin.log(Level.WARNING, "data.yml contem um UUID invalido em InvisiblePlayers: \""
                            + raw + "\" (ignorado)");
                }
            }
        }
        // normaliza o arquivo (remove entradas invalidas/duplicadas) sem travar o enable
        scheduleSave();
    }

    @Override
    public boolean isVanished(final UUID uuid) {
        return uuid != null && vanishedPlayers.contains(uuid);
    }

    @Override
    public void setVanishedState(final UUID uuid, String name, boolean hide, String causeName) {
        if (uuid == null) {
            return;
        }
        PlayerVanishStateChangeEvent event = new PlayerVanishStateChangeEvent(uuid, name, hide, causeName);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return;
        }
        boolean changed = hide ? vanishedPlayers.add(uuid) : vanishedPlayers.remove(uuid);
        if (hide) {
            knownNames.put(uuid, name == null || name.isBlank() ? "network" : name);
        }
        if (changed) {
            scheduleSave();
        }
    }

    @Override
    public Set<UUID> getVanishedPlayers() {
        return Set.copyOf(vanishedPlayers);
    }

    @Override
    public Collection<UUID> getOnlineVanishedPlayers() {
        if (vanishedPlayers.isEmpty() || onlinePlayers.isEmpty()) {
            return Collections.emptySet();
        }
        Set<UUID> online = new HashSet<>();
        for (UUID uuid : vanishedPlayers) {
            if (onlinePlayers.contains(uuid)) {
                online.add(uuid);
            }
        }
        return online;
    }

    /** Contagem online sem tocar em {@code Bukkit.getOnlinePlayers()} (seguro na thread de ping). */
    public int getOnlineCount() {
        return onlinePlayers.size();
    }

    public void markOnline(UUID uuid) {
        if (uuid != null) {
            onlinePlayers.add(uuid);
        }
    }

    public void markOffline(UUID uuid) {
        if (uuid != null) {
            onlinePlayers.remove(uuid);
        }
    }

    /** Nome conhecido do cache; nunca le YAML. */
    public String getKnownName(UUID uuid) {
        String name = uuid == null ? null : knownNames.get(uuid);
        return name == null || name.isBlank() ? "network" : name;
    }

    public UUID getVanishedUUIDFromNameOnFile(String name) {
        if (name == null) {
            return null;
        }
        for (Map.Entry<UUID, String> entry : knownNames.entrySet()) {
            if (entry.getValue().equalsIgnoreCase(name)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * Grava agora, cancelando o debounce pendente. Usado no reload (sem desligar o manager).
     */
    public void flushPending() {
        cancelPendingSave();
        saveNow();
    }

    /**
     * Grava agora e desliga novos agendamentos. Obrigatorio no {@code onDisable()}.
     */
    public void flushSync() {
        shuttingDown = true;
        cancelPendingSave();
        saveNow();
    }

    private void scheduleSave() {
        if (shuttingDown) {
            return;
        }
        if (!saveQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            pendingSave = plugin.getServer().getAsyncScheduler().runDelayed(plugin, task -> {
                saveQueued.set(false);
                pendingSave = null;
                saveNow();
            }, SAVE_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            saveQueued.set(false);
            // Sem scheduler (shutdown/reload em andamento): grava direto sob lock.
            saveNow();
        }
    }

    private void cancelPendingSave() {
        ScheduledTask task = pendingSave;
        pendingSave = null;
        saveQueued.set(false);
        if (task == null) {
            return;
        }
        try {
            task.cancel();
        } catch (Throwable ignored) {
            // task ja executou/foi cancelada
        }
    }

    private void saveNow() {
        try {
            List<String> ids = new ArrayList<>(vanishedPlayers.size());
            for (UUID uuid : vanishedPlayers) {
                ids.add(uuid.toString());
            }
            // ioLock + escrita atomica ficam no ConfigMgr (compartilhado com os comandos).
            plugin.getConfigMgr().mutatePlayerDataAtomic(data -> {
                data.set("InvisiblePlayers", ids);
                for (Map.Entry<UUID, String> entry : knownNames.entrySet()) {
                    data.set("PlayerData." + entry.getKey() + ".information.name", entry.getValue());
                }
            });
        } catch (Exception e) {
            plugin.logException(e);
        }
    }
}
