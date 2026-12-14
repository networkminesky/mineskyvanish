package net.mineskyvanish.plugin.features;

import net.mineskyvanish.plugin.MineSkyVanish;
import net.mineskyvanish.api.vanish.events.PlayerShowEvent;
import net.mineskyvanish.plugin.hooks.OpenInvHook;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.*;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.bukkit.Material.*;

/**
 * Abre baus "silenciosamente" entrando temporariamente em SPECTATOR.
 *
 * <p>Folia: todo estado e indexado por UUID, as mutacoes rodam na regiao do jogador e o
 * teleporte usa {@code teleportAsync}. {@code onDisable} apenas limpa o mapa (nunca agenda
 * tasks nem toca em entidades durante shutdown).</p>
 */
public class SilentOpenChest extends Feature {

    private final Map<UUID, StateInfo> playerStateInfoMap = new ConcurrentHashMap<>();

    private final Collection<Material> additionalChestMaterials;

    public SilentOpenChest(MineSkyVanish plugin) {
        super(plugin);
        additionalChestMaterials = new ArrayList<>();
        if (plugin.getVersionUtil().isOneDotXOrHigher(11)) {
            try {
                //noinspection unused
                InventoryType testInvType = InventoryType.SHULKER_BOX;
                additionalChestMaterials.addAll(Arrays.asList(BLACK_SHULKER_BOX, BLUE_SHULKER_BOX, BROWN_SHULKER_BOX,
                        CYAN_SHULKER_BOX, GRAY_SHULKER_BOX, GREEN_SHULKER_BOX, LIGHT_BLUE_SHULKER_BOX,
                        LIME_SHULKER_BOX, MAGENTA_SHULKER_BOX, ORANGE_SHULKER_BOX, PINK_SHULKER_BOX,
                        PURPLE_SHULKER_BOX, RED_SHULKER_BOX, WHITE_SHULKER_BOX,
                        YELLOW_SHULKER_BOX));
                try {
                    additionalChestMaterials.add(LIGHT_GRAY_SHULKER_BOX);
                } catch (NoSuchFieldError e) {
                    // old name
                    additionalChestMaterials.add(Material.valueOf("SILVER_SHULKER_BOX"));
                }
                try {
                    additionalChestMaterials.add(SHULKER_BOX);
                } catch (NoSuchFieldError ignored) {
                    // no standard shulker box in old versions
                }
                if (plugin.getVersionUtil().isOneDotXOrHigher(14)) {
                    additionalChestMaterials.add(Material.valueOf("BARREL"));
                }
            } catch (NoSuchFieldError | IllegalArgumentException ignored) {
                // no shulker box support in very old versions
            }
        }
    }

    @Override
    public void onDisable() {
        // Shutdown/reload: nao agenda tasks. Restaura o gamemode/voo inline (best effort)
        // para o playerdata nao salvar SPECTATOR; qualquer falha de regiao e ignorada.
        for (Map.Entry<UUID, StateInfo> entry : playerStateInfoMap.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                continue;
            }
            StateInfo stateInfo = entry.getValue();
            try {
                player.setGameMode(stateInfo.gameMode());
                player.setAllowFlight(stateInfo.canFly());
                player.setFlying(stateInfo.isFlying());
            } catch (Throwable ignored) {
                // regiao indisponivel durante shutdown
            }
        }
        playerStateInfoMap.clear();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSpectatorClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) {
            return;
        }
        if (!plugin.getVanishStateMgr().isVanished(p.getUniqueId())) {
            return;
        }
        if (!playerStateInfoMap.containsKey(p.getUniqueId())) {
            return;
        }
        if (p.getGameMode() == GameMode.SPECTATOR) {
            e.setCancelled(false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        StateInfo stateInfo = playerStateInfoMap.remove(p.getUniqueId());
        if (stateInfo == null) {
            return;
        }
        // Restaura no quit para o playerdata nao salvar SPECTATOR/flight.
        p.setGameMode(stateInfo.gameMode());
        p.setAllowFlight(stateInfo.canFly());
        p.setFlying(stateInfo.isFlying());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (playerStateInfoMap.containsKey(p.getUniqueId())
                && e.getCause() == PlayerTeleportEvent.TeleportCause.SPECTATE) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onReappear(PlayerShowEvent e) {
        Player p = e.getPlayer();
        StateInfo stateInfo = playerStateInfoMap.remove(p.getUniqueId());
        if (stateInfo == null) {
            return;
        }
        p.closeInventory();
        restoreState(stateInfo, p);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        StateInfo stateInfo = playerStateInfoMap.get(p.getUniqueId());
        if (stateInfo == null) {
            return;
        }
        Location loc = e.getTo() != null ? e.getTo() : e.getFrom();
        if (stateInfo.openLoc().distance(loc) > .5 && playerStateInfoMap.remove(p.getUniqueId(), stateInfo)) {
            p.closeInventory();
            restoreState(stateInfo, p);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onGameModeChange(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        if (playerStateInfoMap.containsKey(p.getUniqueId()) && e.getNewGameMode() != GameMode.SPECTATOR) {
            // Don't let low-priority event listeners cancel the gamemode change
            if (e.isCancelled()) {
                e.setCancelled(false);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChestInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!plugin.getVanishStateMgr().isVanished(p.getUniqueId())
                || !p.hasPermission("mineskyvanish.silentchest")) {
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (p.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        //noinspection deprecation,ConstantConditions
        if (p.isSneaking() && p.getItemInHand() != null
                && (p.getItemInHand().getType().isBlock() || p.getItemInHand().getType() == ITEM_FRAME)
                && p.getItemInHand().getType() != Material.AIR) {
            return;
        }
        Block block = e.getClickedBlock();
        if (block == null) {
            return;
        }
        if (block.getType() == ENDER_CHEST) {
            e.setCancelled(true);
            p.openInventory(p.getEnderChest());
            return;
        }
        if (!(block.getType() == CHEST || block.getType() == TRAPPED_CHEST
                || plugin.getVersionUtil().isOneDotXOrHigher(11) && additionalChestMaterials.contains(block.getType()))) {
            return;
        }
        StateInfo stateInfo = StateInfo.extract(p);
        p.setVelocity(new Vector(0, 0, 0));
        playerStateInfoMap.put(p.getUniqueId(), stateInfo);
        p.setGameMode(GameMode.SPECTATOR);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChestClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) {
            return;
        }
        UUID uuid = p.getUniqueId();
        if (!playerStateInfoMap.containsKey(uuid)) {
            return;
        }
        // EntityScheduler: roda na regiao do jogador, nunca no scheduler global do Bukkit.
        p.getScheduler().runDelayed(plugin, task -> {
            StateInfo stateInfo = playerStateInfoMap.get(uuid);
            if (stateInfo == null) {
                return;
            }
            restoreState(stateInfo, p);
            playerStateInfoMap.remove(uuid, stateInfo);
        }, null, 1L);
    }

    private void restoreState(StateInfo stateInfo, Player player) {
        if (!player.isOnline()) {
            return;
        }
        player.setGameMode(stateInfo.gameMode());
        player.teleportAsync(player.getLocation().add(0, 0.2, 0));
        player.getScheduler().runDelayed(plugin, task -> {
            if (!player.isOnline()) {
                return;
            }
            player.setAllowFlight(stateInfo.canFly());
            player.setFlying(stateInfo.isFlying());
        }, null, 1L);
    }

    @Override
    public boolean isActive() {
        return plugin.getSettings().getBoolean("InvisibilityFeatures.OpenChestsSilently")
                && !(plugin.getPluginHookMgr() != null && plugin.getPluginHookMgr().isHookActive(OpenInvHook.class));
    }

    public boolean hasSilentlyOpenedChest(Player player) {
        return player != null && playerStateInfoMap.containsKey(player.getUniqueId());
    }

    private record StateInfo(boolean canFly, boolean isFlying, GameMode gameMode, Location openLoc) {

        static StateInfo extract(Player p) {
            return new StateInfo(
                    p.getAllowFlight(),
                    p.isFlying(),
                    p.getGameMode(),
                    p.getLocation()
            );
        }
    }
}
