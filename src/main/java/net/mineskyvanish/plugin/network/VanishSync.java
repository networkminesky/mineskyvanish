package net.mineskyvanish.plugin.network;

import net.mineskyvanish.plugin.MineSkyVanish;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

public final class VanishSync implements Listener, PluginMessageListener {

    private static final long REJECT_LOG_WINDOW_MS = 30_000L;
    private static final String DEFAULT_SERVER_NAME = "lobby";

    private final MineSkyVanish plugin;
    private volatile VanishFrames frames;
    private volatile String serverName;
    private volatile String permission;
    private volatile boolean enabled;
    private volatile boolean debug;
    private final ConcurrentHashMap<UUID, Boolean> authoritative = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> switchUntil = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RemoteVanish> network = new ConcurrentHashMap<>();
    private final ConcurrentHashMap.KeySetView<UUID, Boolean> suppressEcho = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> lastPublishAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Boolean> lastPublishState = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> helloAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RejectionLog> rejectionLogs = new ConcurrentHashMap<>();
    /** seq local dos frames enviados ao proxy (v2 sync2). */
    private final AtomicLong localSeq = new AtomicLong();
    /** Sessao do proxy (proxyBootId) + ultimo seq aceito por UUID. */
    private volatile long sessionBootId = 0L;
    private final ConcurrentHashMap<UUID, Seen> seenByProxy = new ConcurrentHashMap<>();

    public VanishSync(MineSkyVanish plugin) {
        this.plugin = plugin;
        String secret = plugin.getSettings().getString("Network.SharedSecret", VanishFrames.DEFAULT_SECRET);
        this.frames = new VanishFrames(secret);
        String configuredName = plugin.getSettings().getString("Network.ServerName", DEFAULT_SERVER_NAME);
        this.serverName = configuredName == null ? "" : configuredName.trim();
        this.permission = plugin.getSettings().getString("Network.SyncPermission", "mineskyvanish.use");
        this.enabled = plugin.getSettings().getBoolean("Network.Enabled", true) && frames.isActive();
        this.debug = plugin.getSettings().getBoolean("Network.Debug", false);

        String configured = plugin.getSettings().getString("Network.SharedSecret");
        if (configured == null || configured.isBlank() || frames.isDefaultSecret()) {
            plugin.log(Level.SEVERE, "[VANISH][SEVERE] Network.SharedSecret ausente ou igual a \"minesky-vanish-change-me\". "
                    + "Qualquer backend com o segredo padrao pode forjar vanish. Troque o secret nos 3 config.yml "
                    + "(MineSkyProxy, AnarchyVanish e MineSkyVanish). A rede continua ATIVA para nao derrubar producao.");
        } else if (!this.enabled) {
            plugin.log(Level.WARNING, "Rede de vanish desligada (Network.Enabled).");
        }
        if (this.serverName.isBlank()) {
            plugin.log(Level.WARNING, "[VANISH][WARN] Network.ServerName esta vazio. Defina exatamente o nome deste "
                    + "servidor no velocity.toml (ex.: \"anarquia\"). Sem isso o roteamento dos frames nao funciona.");
        }
        boolean section = plugin.getSettings().isSet("Network");
        plugin.log(Level.INFO, "[VANISH] Network " + (section ? "carregado do config.yml" : "ausente, fallback")
                + ". ServerName=\"" + this.serverName + "\" (deve bater com o velocity.toml), SharedSecret="
                + (frames.isDefaultSecret() ? "PADRAO" : "customizado") + ", protocolo v2, Debug="
                + (debug ? "on" : "off") + ".");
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
        UUID uuid = player.getUniqueId();
        authoritative.put(uuid, vanished);
        long now = System.currentTimeMillis();
        Boolean previous = lastPublishState.put(uuid, vanished);
        Long previousAt = lastPublishAt.put(uuid, now);
        if (previous != null && previous == vanished && previousAt != null && now - previousAt < 1000L) {
            return;
        }
        VanishFrames.Entry entry = new VanishFrames.Entry(uuid, vanished, localSeq.incrementAndGet(),
                now, player.getName(), serverName);
        byte[] payload = frames.encodeV2(VanishFrames.SUB_SYNC2, 0L, serverName, List.of(entry));
        if (payload != null) {
            player.sendPluginMessage(plugin, VanishFrames.CHANNEL, payload);
            logDebug("[VANISH] vanish-sync2 " + player.getName() + " vanished=" + vanished
                    + " (" + payload.length + " bytes).");
        }
    }

    public void requestConfirmation(Player player) {
        sendHello(player);
    }

    /**
     * Publica o estado de um jogador OFFLINE (ex.: /av off <nome>) via um carrier online,
     * evitando divergencia permanente entre backend e proxy.
     */
    public void publishOfflineState(UUID uuid, String playerName, boolean vanished) {
        if (!enabled || uuid == null) {
            return;
        }
        VanishFrames.Entry entry = new VanishFrames.Entry(uuid, vanished, localSeq.incrementAndGet(),
                System.currentTimeMillis(), playerName == null ? "" : playerName, serverName);
        byte[] payload = frames.encodeV2(VanishFrames.SUB_SYNC2, 0L, serverName, List.of(entry));
        if (payload == null) {
            logDebug("[VANISH] sync2 offline nao gerado para " + uuid + ".");
            return;
        }
        for (Player carrier : Bukkit.getOnlinePlayers()) {
            if (!carrier.getListeningPluginChannels().contains(VanishFrames.CHANNEL)) {
                continue;
            }
            carrier.sendPluginMessage(plugin, VanishFrames.CHANNEL, payload);
            logDebug("[VANISH] sync2 offline de " + playerName + " enviado via " + carrier.getName() + ".");
            return;
        }
        logDebug("[VANISH] sync2 offline de " + playerName
                + " sem carrier com o canal aberto; estado fica so local ate o proximo vanish-join.");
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
        byte[] hello = frames.encodeV2(VanishFrames.SUB_HELLO2, 0L, serverName, List.of());
        if (hello != null) {
            player.sendPluginMessage(plugin, VanishFrames.CHANNEL, hello);
            logDebug("[VANISH] vanish-hello2 de " + player.getName() + " (" + hello.length + " bytes).");
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        if (!enabled || !VanishFrames.CHANNEL.equals(channel)) {
            return;
        }
        if (message == null || message.length == 0) {
            return;
        }
        if (message.length > VanishFrames.MAX_FRAME_BYTES) {
            logRejected("oversize", "Frame de " + message.length + " bytes acima do limite de "
                    + VanishFrames.MAX_FRAME_BYTES + ". Descartado antes do parse.");
            return;
        }
        String peeked = frames.peekSub(message);
        if (peeked != null && VanishFrames.isV2Sub(peeked)) {
            VanishFrames.V2Frame frame = frames.decodeV2(message);
            if (frame == null) {
                logRejected("malformed2", "Frame v2 malformado. " + frames.describe(message) + ".");
                return;
            }
            String reason = frames.rejectV2(frame);
            if (reason != null) {
                logRejected("reject2:" + reason, "Frame " + frame.sub() + " rejeitado: " + reason + ".");
                return;
            }
            handleV2(frame);
            return;
        }

        VanishFrames.Frame frame = frames.decode(message);
        if (frame == null) {
            String sub = frames.peekSub(message);
            if (sub != null && sub.startsWith("vanish-")) {
                logRejected("malformed", "Frame rejeitado: malformado. " + frames.describe(message) + ".");
            }
            return;
        }
        if (frame.sub() == null || !frame.sub().startsWith("vanish-")) {
            return;
        }
        String reason = frames.rejectFrame(frame);
        if (reason != null) {
            logRejected("reject:" + reason, "Frame " + frame.sub() + " rejeitado: " + reason + ".");
            return;
        }
        if (frame.currentServer() != null && !frame.currentServer().isBlank()
                && !frame.currentServer().equalsIgnoreCase(serverName)) {
            logDebug("[VANISH] Frame " + frame.sub() + " recebido com ServerName local=\"" + serverName
                    + "\" payload=\"" + frame.currentServer() + "\" (origem remota).");
        }
        switch (frame.sub()) {
            case VanishFrames.SUB_PRESENCE -> handlePresenceFrame(frame);
            case VanishFrames.SUB_SWITCH -> switchUntil.put(frame.uuid(), System.currentTimeMillis() + 15_000L);
            case VanishFrames.SUB_JOIN -> handleJoinFrame(frame);
            case VanishFrames.SUB_APPLY -> handleApplyFrame(frame);
            default -> {
                // subcanal desconhecido (versao futura): ignorado de proposito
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
        Player viewer = event.getPlayer();
        boolean vanished = plugin.getVanishStateMgr().isVanished(target.getUniqueId());
        boolean canSee = plugin.hasPermissionToSee(viewer, target);
        if (vanished && !canSee) {
            // Auto-cura: o tracker ia adicionar o alvo agora; garante o hide no mapa/cliente.
            if (!plugin.getVisibilityChanger().getHider().isHidden(target, viewer)) {
                plugin.getVisibilityChanger().getHider().setHidden(target, viewer, true);
            }
            event.setCancelled(true);
            return;
        }
        if (!vanished && plugin.getVisibilityChanger().getHider().isHidden(target, viewer)) {
            // Divergencia: o alvo nao esta mais vanished mas o viewer ainda o oculta.
            plugin.getVisibilityChanger().getHider().setHidden(target, viewer, false);
            return;
        }
        if (vanished && canSee && plugin.getVisibilityChanger().getHider().isHidden(target, viewer)) {
            // Divergencia de permissao: o viewer agora pode ver, mas o cache ainda o oculta.
            plugin.getVisibilityChanger().getHider().setHidden(target, viewer, false);
        }
    }

    /**
     * Limpeza de memoria no quit. NAO grava {@code false}: o estado persistido de quem
     * deslogou vanished e decisao do data.yml/ReappearOnQuit, nao do cache de rede.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuitCleanup(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        authoritative.remove(uuid);
        switchUntil.remove(uuid);
        lastPublishAt.remove(uuid);
        lastPublishState.remove(uuid);
        helloAt.remove(uuid);
        network.remove(uuid);
        seenByProxy.remove(uuid);
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Re-le apenas {@code Network.*} e refaz o handshake. Nao recria listeners nem
     * usa onDisable/onEnable; limpa caches proprios para nao ficar com seq/sessao velhos.
     */
    public void reload() {
        String secret = plugin.getSettings().getString("Network.SharedSecret", VanishFrames.DEFAULT_SECRET);
        String configuredName = plugin.getSettings().getString("Network.ServerName", DEFAULT_SERVER_NAME);
        this.frames = new VanishFrames(secret);
        this.serverName = configuredName == null ? "" : configuredName.trim();
        this.permission = plugin.getSettings().getString("Network.SyncPermission", "mineskyvanish.use");
        this.enabled = plugin.getSettings().getBoolean("Network.Enabled", true) && frames.isActive();
        this.debug = plugin.getSettings().getBoolean("Network.Debug", false);

        authoritative.clear();
        switchUntil.clear();
        network.clear();
        lastPublishAt.clear();
        lastPublishState.clear();
        helloAt.clear();
        seenByProxy.clear();
        sessionBootId = 0L;
        rejectionLogs.clear();

        logDebug("[VANISH] Network recarregado (ServerName=\"" + serverName + "\", Debug=" + debug + ").");
        if (!enabled) {
            return;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.getScheduler().run(plugin, task -> sendHello(online), null);
        }
    }

    /** Limpeza de shutdown: sem I/O e sem agendar nada. */
    public void shutdown() {
        authoritative.clear();
        switchUntil.clear();
        network.clear();
        lastPublishAt.clear();
        lastPublishState.clear();
        helloAt.clear();
        seenByProxy.clear();
        rejectionLogs.clear();
    }

    // ------------------------------------------------------------------ v2

    private void handleV2(VanishFrames.V2Frame frame) {
        String sub = frame.sub();
        if (VanishFrames.SUB_SYNC2.equals(sub) || VanishFrames.SUB_HELLO2.equals(sub)) {
            // Frames backend -> proxy; ignorados se chegarem em um backend.
            return;
        }
        if (frame.proxyBootId() == 0L) {
            logRejected("v2:noboot", "Frame " + sub + " sem proxyBootId. Descartado.");
            return;
        }
        ensureSession(frame.proxyBootId());
        for (VanishFrames.Entry entry : frame.entries()) {
            handleV2Entry(frame, entry);
        }
    }

    /**
     * Se o proxy reiniciar, o proxyBootId muda e o lastSeq daquela UUID e resetado,
     * garantindo que os primeiros applies do novo proxy nao sejam descartados.
     */
    private void ensureSession(long bootId) {
        if (sessionBootId == bootId) {
            return;
        }
        synchronized (this) {
            if (sessionBootId == bootId) {
                return;
            }
            sessionBootId = bootId;
            seenByProxy.clear();
            logDebug("[VANISH] Nova sessao do proxy (bootId=" + bootId + "); sequencias resetadas.");
        }
    }

    private void handleV2Entry(VanishFrames.V2Frame frame, VanishFrames.Entry entry) {
        UUID uuid = entry.uuid();
        if (!acceptSeq(uuid, entry)) {
            logDebug("[VANISH] v2 fora de ordem para " + uuid + " (seq=" + entry.seq() + "). Descartado.");
            return;
        }
        String target = frame.targetServer() == null ? "" : frame.targetServer();
        boolean local = target.isBlank() || target.equalsIgnoreCase(serverName);
        if (!local) {
            trackRemote(target, entry);
            return;
        }
        network.remove(uuid);
        authoritative.put(uuid, entry.vanished());
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline()) {
            online.getScheduler().run(plugin, task -> applyOnline(online, entry.vanished()), null);
        } else {
            applyOffline(uuid, entry.vanished());
        }
    }

    private boolean acceptSeq(UUID uuid, VanishFrames.Entry entry) {
        final boolean[] accepted = {false};
        seenByProxy.compute(uuid, (ignored, previous) -> {
            if (previous != null && entry.seq() <= previous.seq()) {
                return previous;
            }
            accepted[0] = true;
            return new Seen(entry.seq(), entry.stateTs());
        });
        return accepted[0];
    }

    private void trackRemote(String target, VanishFrames.Entry entry) {
        String origin = entry.originServer() == null || entry.originServer().isBlank()
                ? target : entry.originServer();
        if (!entry.vanished() || origin.isBlank() || origin.equalsIgnoreCase(serverName)) {
            network.remove(entry.uuid());
            return;
        }
        String name = entry.playerName() == null || entry.playerName().isBlank()
                ? entry.uuid().toString().substring(0, 8) : entry.playerName();
        network.put(entry.uuid(), new RemoteVanish(entry.uuid(), name, origin));
    }

    // ------------------------------------------------------------------ v1 (rollback/compat)

    private void handlePresenceFrame(VanishFrames.Frame frame) {
        network.remove(frame.uuid());
        logDebug("[VANISH] presenca remota removida para " + frame.uuid() + ".");
    }

    /**
     * {@code vanish-join} e enderecado a este backend (enviado pelo proxy antes do jogador entrar).
     * Aceito mesmo com o jogador ainda nao online; por isso o estado e persistido localmente.
     */
    private void handleJoinFrame(VanishFrames.Frame frame) {
        UUID uuid = frame.uuid();
        boolean vanished = frame.vanished();
        network.remove(uuid);
        authoritative.put(uuid, vanished);
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline()) {
            logDebug("[VANISH] vanish-join " + frame.playerName() + " vanished=" + vanished + " (ja online; aplicando).");
            online.getScheduler().run(plugin, task -> applyOnline(online, vanished), null);
            return;
        }
        logDebug("[VANISH] vanish-join " + frame.playerName() + " vanished=" + vanished + " (entrando; persistindo estado local).");
        applyOffline(uuid, vanished);
    }

    /**
     * {@code vanish-apply} v1 so altera o estado local quando o jogador esta realmente neste
     * backend. Para jogadores de outros servidores apenas atualizamos a lista remota.
     */
    private void handleApplyFrame(VanishFrames.Frame frame) {
        UUID uuid = frame.uuid();
        track(frame);
        Player online = Bukkit.getPlayer(uuid);
        if (online == null || !online.isOnline()) {
            logDebug("[VANISH] vanish-apply " + frame.playerName() + " ignorado localmente (nao esta neste servidor).");
            return;
        }
        authoritative.put(uuid, frame.vanished());
        online.getScheduler().run(plugin, task -> applyOnline(online, frame.vanished()), null);
    }

    // ------------------------------------------------------------------ estado local

    private void applyOnline(Player player, boolean vanished) {
        if (!player.isOnline()) {
            return;
        }
        final UUID uuid = player.getUniqueId();
        boolean allowed = player.hasPermission(permission);
        boolean target = vanished && allowed;
        boolean fileVanished = plugin.getVanishStateMgr().isVanished(uuid);
        if (target) {
            if (!fileVanished || !plugin.getVisibilityChanger().hasHiddenState(player)) {
                logDebug("[VANISH] apply true para " + player.getName() + ". data.yml/hider desalinhados.");
                suppressEcho.add(uuid);
                try {
                    plugin.getVisibilityChanger().hidePlayer(player, null, true);
                } finally {
                    suppressEcho.remove(uuid);
                }
            }
            plugin.getVisibilityChanger().refreshFlightLater(player, true);
            return;
        }
        boolean hiderStale = plugin.getVisibilityChanger().hasHiddenState(player);
        if (!fileVanished && !player.hasMetadata("vanished") && !hiderStale) {
            return;
        }
        logDebug("[VANISH] apply false para " + player.getName() + ". Limpando cache, hider e visibilidade.");
        suppressEcho.add(uuid);
        try {
            authoritative.put(uuid, false);
            player.removeMetadata("vanished", plugin);
            if (plugin.getActionBarMgr() != null) {
                plugin.getActionBarMgr().removeActionBar(player);
            }
            plugin.getVisibilityChanger().showPlayer(player, null, true);
            plugin.getVisibilityChanger().adjustFlight(player, false);
            plugin.getVisibilityChanger().refreshFlightLater(player, false);
        } finally {
            suppressEcho.remove(uuid);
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

    private void applyOffline(UUID uuid, boolean vanished) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline()) {
            online.getScheduler().run(plugin, task -> applyOnline(online, vanished), null);
            return;
        }
        if (plugin.getVanishStateMgr().isVanished(uuid) == vanished) {
            return;
        }
        String name = plugin.getVanishStateMgr().getKnownName(uuid);
        suppressEcho.add(uuid);
        try {
            plugin.getVanishStateMgr().setVanishedState(uuid, name, vanished, "network");
        } finally {
            suppressEcho.remove(uuid);
        }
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

    private void logDebug(String message) {
        if (debug) {
            plugin.log(Level.INFO, message);
        }
    }

    private void logRejected(String key, String message) {
        RejectionLog limit = rejectionLogs.computeIfAbsent(key, ignored -> new RejectionLog(REJECT_LOG_WINDOW_MS));
        if (!limit.tryAcquire(System.currentTimeMillis())) {
            return;
        }
        long suppressed = limit.takeSuppressed();
        plugin.log(Level.WARNING, "[VANISH][WARN] " + message
                + (suppressed > 0 ? " (mais " + suppressed + " repeticao(oes) suprimida(s))" : ""));
    }

    public record RemoteVanish(UUID uuid, String name, String server) {
    }

    private record Seen(long seq, long stateTs) {
    }

    private static final class RejectionLog {
        private final long windowMs;
        private long nextAt;
        private long suppressed;

        private RejectionLog(long windowMs) {
            this.windowMs = windowMs;
        }

        private synchronized boolean tryAcquire(long now) {
            if (now < nextAt) {
                suppressed++;
                return false;
            }
            nextAt = now + windowMs;
            return true;
        }

        private synchronized long takeSuppressed() {
            long value = suppressed;
            suppressed = 0;
            return value;
        }
    }
}
