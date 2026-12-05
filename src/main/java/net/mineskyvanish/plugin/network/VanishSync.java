package net.mineskyvanish.plugin.network;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class VanishSync implements Listener, PluginMessageListener {

    private final MineSkyVanish plugin;
    private final VanishFrames frames;
    private final String serverName;
    private final String permission;
    private final boolean enabled;
    private final ConcurrentHashMap<UUID, Boolean> authoritative = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> switchUntil = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RemoteVanish> network = new ConcurrentHashMap<>();
    private final ConcurrentHashMap.KeySetView<UUID, Boolean> suppressEcho = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> lastPublishAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Boolean> lastPublishState = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> helloAt = new ConcurrentHashMap<>();

    public VanishSync(MineSkyVanish plugin) {
        this.plugin = plugin;
        String secret = plugin.getSettings().getString("Network.SharedSecret", VanishFrames.DEFAULT_SECRET);
        this.frames = new VanishFrames(secret);
        this.serverName = plugin.getSettings().getString("Network.ServerName", "lobby");
        this.permission = plugin.getSettings().getString("Network.SyncPermission", "mineskyvanish.use");
        this.enabled = plugin.getSettings().getBoolean("Network.Enabled", true) && frames.isActive();
        String configured = plugin.getSettings().getString("Network.SharedSecret");
        if (configured == null || configured.isBlank() || frames.isDefaultSecret()) {
            plugin.log(Level.WARNING, "[VANISH][WARN] Network.SharedSecret ausente ou igual a \"minesky-vanish-change-me\". Altere o config.yml e use o mesmo valor no MineSkyProxy, Anarchy e no outro backend.");
        } else if (!this.enabled) {
            plugin.log(Level.WARNING, "Rede de vanish desligada (Network.Enabled).");
        }
        boolean section = plugin.getSettings().isSet("Network");
        plugin.log(Level.INFO, "[VANISH] Network " + (section ? "carregado do config.yml" : "ausente, fallback")
                + ". ServerName=" + serverName + " é só rótulo e não rejeita pacotes. SharedSecret="
                + (frames.isDefaultSecret() ? "padrão" : "customizado") + ".");
    }

    public Boolean knownState(UUID uuid) {
        return authoritative.get(uuid);
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean shouldPublish(UUID uuid) {
        return enabled && uuid != null && !suppressEcho.contains(uuid);
    }

    public boolean consumeSwitch(UUID uuid) {
        Long until = switchUntil.remove(uuid);
        return until != null && until > System.currentTimeMillis();
    }

    public void publish(Player player, boolean vanished) {
        if (!shouldPublish(player.getUniqueId())) {
            return;
        }
        long now = System.currentTimeMillis();
        Boolean previous = lastPublishState.put(player.getUniqueId(), vanished);
        Long previousAt = lastPublishAt.put(player.getUniqueId(), now);
        if (previous != null && previous == vanished && previousAt != null && now - previousAt < 1000L) {
            return;
        }
        byte[] payload = frames.encode(VanishFrames.SUB_SYNC, player.getUniqueId(), vanished, serverName, player.getName(), serverName);
        if (payload != null) {
            player.sendPluginMessage(plugin, VanishFrames.CHANNEL, payload);
            plugin.log(Level.INFO, "[VANISH] vanish-sync " + player.getName() + " vanished=" + vanished
                    + " (" + payload.length + " bytes, ServerName local=" + serverName + ").");
        }
    }

    public void requestConfirmation(Player player) {
        sendHello(player);
    }

    public void sendHello(Player player) {
        if (!enabled || player == null || !player.isOnline()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(VanishFrames.CHANNEL)) {
            return;
        }
        long now = System.currentTimeMillis();
        Long previous = helloAt.put(player.getUniqueId(), now);
        if (previous != null && now - previous < 1000L) {
            return;
        }
        byte[] hello = frames.encode(VanishFrames.SUB_HELLO, player.getUniqueId(), false, serverName, player.getName(), serverName);
        if (hello != null) {
            player.sendPluginMessage(plugin, VanishFrames.CHANNEL, hello);
            plugin.log(Level.INFO, "[VANISH] vanish-hello de " + player.getName() + " (" + hello.length + " bytes).");
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        if (!enabled || !VanishFrames.CHANNEL.equals(channel)) {
            return;
        }
        VanishFrames.Frame frame = frames.decode(message);
        if (frame == null) {
            String sub = frames.peekSub(message);
            if (sub != null && sub.startsWith("vanish-")) {
                plugin.log(Level.WARNING, "[VANISH][WARN] Frame rejeitado: malformado. " + frames.describe(message) + ".");
            }
            return;
        }
        if (frame.sub() == null || !frame.sub().startsWith("vanish-")) {
            return;
        }
        String reason = frames.rejectFrame(frame);
        if (reason != null) {
            plugin.log(Level.WARNING, "[VANISH][WARN] Frame " + frame.sub() + " rejeitado: " + reason + ".");
            return;
        }
        if (frame.currentServer() != null && !frame.currentServer().isBlank()
                && !frame.currentServer().equalsIgnoreCase(serverName)) {
            plugin.log(Level.INFO, "[VANISH] ServerName local=" + serverName + " payload=" + frame.currentServer()
                    + ". Pacote aceito pelo HMAC.");
        }
        if (VanishFrames.SUB_SWITCH.equals(frame.sub())) {
            switchUntil.put(frame.uuid(), System.currentTimeMillis() + 15_000L);
            return;
        }
        if (!VanishFrames.SUB_APPLY.equals(frame.sub())) {
            return;
        }
        track(frame);
        authoritative.put(frame.uuid(), frame.vanished());
        Player online = Bukkit.getPlayer(frame.uuid());
        if (online != null && online.isOnline()) {
            online.getScheduler().run(plugin, task -> applyOnline(online, frame.vanished()), null);
        } else {
            plugin.getServer().getGlobalRegionScheduler().run(plugin, task -> applyOffline(frame.uuid(), frame.vanished()));
        }
    }

    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (!enabled || Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        UUID uuid = event.getUniqueId();
        long deadline = System.nanoTime() + 250_000_000L;
        while (!authoritative.containsKey(uuid) && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLogin(PlayerLoginEvent event) {
        if (!enabled || event.getResult() != PlayerLoginEvent.Result.ALLOWED) {
            return;
        }
        Player player = event.getPlayer();
        Boolean known = authoritative.get(player.getUniqueId());
        if (known == null) {
            return;
        }
        boolean target = known && player.hasPermission(permission);
        if (plugin.getVanishStateMgr().isVanished(player.getUniqueId()) == target) {
            return;
        }
        suppressEcho.add(player.getUniqueId());
        try {
            plugin.getVanishStateMgr().setVanishedState(player.getUniqueId(), player.getName(), target, "network");
        } finally {
            suppressEcho.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onChannel(PlayerRegisterChannelEvent event) {
        if (!enabled || !VanishFrames.CHANNEL.equals(event.getChannel())) {
            return;
        }
        Player player = event.getPlayer();
        player.getScheduler().run(plugin, task -> sendHello(player), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        requestConfirmation(player);
        player.getScheduler().run(plugin, task -> applyKnown(player), null);
        player.getScheduler().runDelayed(plugin, task -> applyKnown(player), null, 2L);
        player.getScheduler().runDelayed(plugin, task -> applyKnown(player), null, 10L);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTrack(PlayerTrackEntityEvent event) {
        if (!enabled || !(event.getEntity() instanceof Player target)) {
            return;
        }
        if (!plugin.getVanishStateMgr().isVanished(target.getUniqueId())) {
            return;
        }
        if (plugin.hasPermissionToSee(event.getPlayer(), target)) {
            return;
        }
        event.setCancelled(true);
    }

    private void applyOnline(Player player, boolean vanished) {
        if (!player.isOnline()) {
            return;
        }
        boolean allowed = player.hasPermission(permission);
        boolean target = vanished && allowed;
        boolean fileVanished = plugin.getVanishStateMgr().isVanished(player.getUniqueId());
        if (target) {
            if (!fileVanished) {
                plugin.log(Level.INFO, "[VANISH] apply true para " + player.getName() + ". data.yml estava false.");
                suppressEcho.add(player.getUniqueId());
                try {
                    plugin.getVisibilityChanger().hidePlayer(player, null, true);
                } finally {
                    suppressEcho.remove(player.getUniqueId());
                }
            }
            plugin.getVisibilityChanger().refreshFlightLater(player, true);
            return;
        }
        if (!fileVanished && !player.hasMetadata("vanished")) {
            return;
        }
        plugin.log(Level.INFO, "[VANISH] apply false para " + player.getName() + ". Limpando data.yml, visibilidade e fly.");
        suppressEcho.add(player.getUniqueId());
        try {
            if (fileVanished) {
                plugin.getVisibilityChanger().showPlayer(player, null, true);
            }
            if (plugin.getVanishStateMgr().isVanished(player.getUniqueId())) {
                plugin.getVanishStateMgr().setVanishedState(player.getUniqueId(), player.getName(), false, "network");
            }
            player.removeMetadata("vanished", plugin);
            if (plugin.getActionBarMgr() != null) {
                plugin.getActionBarMgr().removeActionBar(player);
            }
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (!viewer.getUniqueId().equals(player.getUniqueId())) {
                    plugin.getVisibilityChanger().getHider().setHidden(player, viewer, false);
                }
            }
            plugin.getVisibilityChanger().adjustFlight(player, false);
            plugin.getVisibilityChanger().refreshFlightLater(player, false);
        } finally {
            suppressEcho.remove(player.getUniqueId());
        }
    }

    private void applyKnown(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Boolean known = authoritative.get(player.getUniqueId());
        if (known == null) {
            return;
        }
        applyOnline(player, known);
    }

    public List<RemoteVanish> remoteVanished() {
        List<RemoteVanish> listed = new ArrayList<>();
        for (RemoteVanish entry : network.values()) {
            if (entry.server() == null || entry.server().isBlank() || entry.server().equalsIgnoreCase(serverName)) {
                continue;
            }
            Player online = Bukkit.getPlayer(entry.uuid());
            if (online != null && online.isOnline()) {
                continue;
            }
            listed.add(entry);
        }
        listed.sort(Comparator.comparing(RemoteVanish::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(listed);
    }

    private void track(VanishFrames.Frame frame) {
        if (!frame.vanished() || frame.currentServer() == null || frame.currentServer().isBlank()
                || frame.currentServer().equalsIgnoreCase(serverName)) {
            network.remove(frame.uuid());
            return;
        }
        String name = frame.playerName() == null || frame.playerName().isBlank()
                ? frame.uuid().toString().substring(0, 8)
                : frame.playerName();
        network.put(frame.uuid(), new RemoteVanish(frame.uuid(), name, frame.currentServer()));
    }

    public record RemoteVanish(UUID uuid, String name, String server) {
    }

    private void applyOffline(UUID uuid, boolean vanished) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline()) {
            online.getScheduler().run(plugin, task -> applyOnline(online, vanished), null);
            return;
        }
        if (plugin.getVanishStateMgr().isVanished(uuid) == vanished) {
            return;
        }
        String name = plugin.getPlayerData().getString("PlayerData." + uuid + ".information.name", "network");
        suppressEcho.add(uuid);
        try {
            plugin.getVanishStateMgr().setVanishedState(uuid, name, vanished, "network");
        } finally {
            suppressEcho.remove(uuid);
        }
    }

}
