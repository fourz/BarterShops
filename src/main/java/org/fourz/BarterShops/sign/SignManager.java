package org.fourz.BarterShops.sign;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.world.WorldLoadEvent;
import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.container.ShopContainer;
import org.fourz.BarterShops.container.factory.ShopContainerFactory;
import org.fourz.BarterShops.shop.ShopMode;
import org.fourz.BarterShops.data.dto.ShopDataDTO;
import org.fourz.BarterShops.data.dto.ShopDataDTO.ShopType;
import org.fourz.BarterShops.service.ShopConfigManager;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.UUID;
import java.util.Optional;

public class SignManager implements Listener {
    private static final String CLASS_NAME = "SignManager";
    private final BarterShops plugin;
    private final LogManager logger;
    private final Map<Location, BarterSign> barterSigns = new ConcurrentHashMap<>();
    private final SignInteraction signInteraction;
    private final ShopConfigManager configManager;
    // Shops deferred because their world wasn't loaded at startup (world name -> list of DTOs)
    private final Map<String, List<ShopDataDTO>> deferredShops = new ConcurrentHashMap<>();

    public SignManager(BarterShops plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, CLASS_NAME);
        this.signInteraction = new SignInteraction(plugin);
        this.configManager = new ShopConfigManager(plugin, plugin.getShopRepository());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);

        // INTEGRATION POINT 5: Timer-based validation removed - replaced by event-driven InventoryValidationListener
        // Previously: startChestValidationTask() ran every 250ms to validate in SETUP mode only
        // Now: InventoryValidationListener validates in ALL modes via inventory events (real-time, lower overhead)

        logger.debug("SignManager initialized");
    }

    // Deprecated timer-based validation removed - see InventoryValidationListener for event-driven replacement
    // Type detection merged into InventoryValidationListener.handleTypeDetection()

    /**
     * Loads persisted signs from the database and populates the in-memory map.
     * Call after database layer is initialized.
     */
    public void loadSignsFromDatabase() {
        if (plugin.getShopRepository() == null) {
            logger.debug("Shop repository not available - skipping sign hydration");
            return;
        }

        try {
            // Synchronous during startup: DB query blocks briefly, then block access
            // runs on main thread (required for Bukkit API safety)
            hydrateAll(migrateRetiredTypes(plugin.getShopRepository().findAllActive().join()));
        } catch (Exception ex) {
            logger.error("Failed to load signs from database", ex);
        }
    }

    /**
     * Replaces the in-memory signs with the database's active shops, for {@code /shop reload}.
     * The shops are read first; only a successful read clears and refills the cache. When the
     * database cannot be read the current signs stay, so shop protection never fails open
     * (fourz/Ravenkaft-Dev#2119: the old clear-then-load emptied the cache on a DB failure and
     * still reported success). Call on the main thread.
     *
     * @return the number of active shops read, or -1 when the read failed and nothing changed
     */
    public int reloadSignsFromDatabase() {
        if (plugin.getShopRepository() == null) {
            logger.warning("Shop repository not available - shop signs not reloaded");
            return -1;
        }
        List<ShopDataDTO> shops;
        try {
            shops = plugin.getShopRepository().findAllActiveOrFail().join();
        } catch (Exception ex) {
            logger.warning("Shop signs not reloaded, the current ones are kept: the database could not be read ("
                    + rootMessage(ex) + ")");
            return -1;
        }
        clearSigns();
        hydrateAll(migrateRetiredTypes(shops));
        return shops.size();
    }

    /**
     * Saves every SELL or BUY row as BARTER (#2882) and returns the list with those rows replaced.
     * A row that fails to save is still loaded as BARTER (SignType maps it) and tried again next
     * start-up. Logs one count line.
     */
    private List<ShopDataDTO> migrateRetiredTypes(List<ShopDataDTO> shops) {
        if (shops == null || shops.isEmpty()) return shops;
        List<ShopDataDTO> out = new ArrayList<>(shops.size());
        int saved = 0;
        int failed = 0;
        for (ShopDataDTO dto : shops) {
            ShopDataDTO barter = org.fourz.BarterShops.service.ShopConfigManager.asBarter(dto);
            if (barter == null) {
                out.add(dto);
                continue;
            }
            try {
                plugin.getShopRepository().saveConfiguration(barter).join();
                saved++;
                out.add(barter);
            } catch (Exception ex) {
                failed++;
                logger.warning("Shop " + dto.shopId() + " (" + dto.shopType() + ") not saved as BARTER: " + rootMessage(ex));
                out.add(dto);
            }
        }
        if (saved > 0 || failed > 0) {
            logger.info("Barter only (#2882): " + saved + " SELL/BUY shop(s) saved as BARTER"
                    + (failed > 0 ? ", " + failed + " failed (retried next start-up)" : ""));
        }
        return out;
    }

    /** Puts each shop into the in-memory map, or defers it when its world is not loaded. */
    private void hydrateAll(List<ShopDataDTO> shops) {
        int loaded = 0;
        int skippedNoSign = 0;
        int deferred = 0;
        deferredShops.clear();
        for (ShopDataDTO shop : shops) {
            Location signLoc = shop.getSignLocation();
            if (signLoc == null || signLoc.getWorld() == null) {
                // World not loaded — defer for later hydration via WorldLoadEvent
                if (shop.locationWorld() != null) {
                    deferredShops.computeIfAbsent(shop.locationWorld(), k -> new ArrayList<>()).add(shop);
                    deferred++;
                }
                continue;
            }

            if (hydrateShop(shop, signLoc)) {
                loaded++;
            } else {
                skippedNoSign++;
            }
        }
        logger.info("Hydrated " + loaded + "/" + shops.size() + " barter signs from database"
            + (deferred > 0 ? " (deferred " + deferred + " in unloaded worlds: " + String.join(", ", deferredShops.keySet()) + ")" : "")
            + (skippedNoSign > 0 ? " (skipped " + skippedNoSign + " no sign block)" : ""));
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
    }

    /**
     * Hydrates a single shop from its DTO into the in-memory map.
     * @return true if successfully hydrated, false if sign block not found
     */
    private boolean hydrateShop(ShopDataDTO shop, Location signLoc) {
        Block block = signLoc.getBlock();
        if (!(block.getState() instanceof Sign)) {
            return false;
        }

        Sign sign = (Sign) block.getState();

        // Unwax signs that may have been incorrectly waxed (restore interaction)
        if (sign.isWaxed()) {
            sign.setWaxed(false);
            sign.update();
            logger.debug("Unwaxed shop " + shop.shopId() + " sign for interaction");
        }

        Container container = findAssociatedContainer(sign);

        BarterSign barterSign = new BarterSign.Builder()
            .id(shop.getShopIdString())
            .owner(shop.ownerUuid())
            .signLocation(signLoc)
            .container(container)
            .mode(ShopMode.BOARD)
            .type(SignType.fromShopType(shop.shopType())) // was hardcoded BARTER; SELL/BUY reset on restart (#2118)
            .signSideDisplayFront(sign.getSide(org.bukkit.block.sign.Side.FRONT))
            .signSideDisplayBack(sign.getSide(org.bukkit.block.sign.Side.BACK))
            .build();

        // Set shop ID for database reference
        barterSign.setShopId(shop.shopId());
        // Restore the group: without it co-owner access died on every restart (#2118)
        barterSign.setGroupId(shop.groupId() != null ? shop.groupId() : 0);

        // Load persisted configuration
        configManager.loadSignConfiguration(barterSign, shop);

        // INTEGRATION POINT 2: Register ShopContainer from persisted configuration
        if (container != null) {
            UUID shopUuid = containerUuidFor(shop.shopId());
            ShopContainer shopContainer = createShopContainerFromBarterSign(barterSign, container, shopUuid);
            plugin.getContainerManager().getValidationListener().registerContainer(shopContainer);
            barterSign.setShopContainerWrapper(shopContainer); // CRITICAL: Set on BarterSign for TradeValidator access
        }

        barterSigns.put(signLoc, barterSign);
        return true;
    }

    private void createBarterSign(Player player, Sign sign, Container container) {
        logger.debug("Creating new barter sign for " + player.getName() + " at " + sign.getLocation());

        String id = java.util.UUID.randomUUID().toString();
        Location signLocation = sign.getBlock().getLocation();

        BarterSign barterSign = new BarterSign.Builder()
            .id(id)
            .owner(player.getUniqueId())
            .signLocation(signLocation)
            .container(container)
            .mode(ShopMode.SETUP)
            .type(SignType.BARTER)
            .signSideDisplayFront(sign.getSide(org.bukkit.block.sign.Side.FRONT))
            .signSideDisplayBack(sign.getSide(org.bukkit.block.sign.Side.BACK))
            .build();

        barterSigns.put(signLocation, barterSign);

        // INTEGRATION POINT 1: Register ShopContainer for real-time validation
        UUID shopUuid = UUID.fromString(id);
        ShopContainer shopContainer = ShopContainerFactory.createContainer(container, shopUuid);
        plugin.getContainerManager().getValidationListener().registerContainer(shopContainer);
        barterSign.setShopContainerWrapper(shopContainer); // CRITICAL: Set on BarterSign for TradeValidator access

        logger.info("Created barter sign (ID: " + id + ") for " + player.getName());

        // Display the sign in SETUP mode so it's not empty
        // Schedule on next tick to ensure block state is ready
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            org.bukkit.block.Block block = signLocation.getBlock();
            if (block.getState() instanceof Sign updatedSign) {
                SignDisplay.updateSign(updatedSign, barterSign);
                logger.debug("Sign display updated for newly created shop");
            }
        });

        // FIX Bug #b9171695: Persist the sign to database
        persistBarterSign(barterSign, container);
    }

    /**
     * Persists a newly created barter sign to the database.
     * This ensures the sign survives server restarts.
     * FIX Bug #b9171695: Persist shops created via [barter] signs
     */
    private void persistBarterSign(BarterSign barterSign, Container container) {
        if (plugin.getShopRepository() == null) {
            logger.warning("Shop repository not available - barter sign will not persist after restart");
            return;
        }

        Location signLoc = barterSign.getSignLocation();
        Location containerLoc = container != null ? container.getLocation() : signLoc;

        // Create DTO for persistence
        ShopDataDTO shopDTO = ShopDataDTO.builder()
            .shopId(0) // ID will be auto-generated by database
            .ownerUuid(barterSign.getOwner())
            .shopName("Barter Shop")
            .shopType(ShopType.BARTER)
            .signLocation(signLoc)
            .chestLocation(containerLoc)
            .isActive(true)
            .metadata(Collections.emptyMap())
            .build();

        // Save asynchronously - don't block the sign creation event
        plugin.getShopRepository().save(shopDTO)
            .thenCompose(savedDTO -> {
                // CRITICAL: Update BarterSign with generated shop ID from database
                barterSign.setShopId(savedDTO.shopId());
                if (plugin.getEconomyCapture() != null) {
                    plugin.getEconomyCapture().shopCreated(savedDTO, barterSign.getOwner());
                }
                logger.debug("Barter sign persisted to database with shop ID: " + savedDTO.shopId());

                // Notify WebUI to revalidate barter shop cache
                notifyShopWebhook(String.valueOf(savedDTO.shopId()));

                // Flush any configuration that was set while the async save was in-flight.
                // Without this, saveSignConfiguration() bails early (shopId <= 0) and the
                // player's offering/payment config is lost on server restart. (#594)
                if (barterSign.getItemOffering() != null || !barterSign.getAcceptedPayments().isEmpty()) {
                    logger.debug("Flushing pending sign configuration for shop ID: " + savedDTO.shopId());
                    saveSignConfiguration(barterSign);
                }

                // Auto-assign to shop group (non-blocking — grouping failure does not prevent shop creation)
                org.fourz.BarterShops.service.IShopGroupService groupService = plugin.getShopGroupService();
                if (groupService != null) {
                    Location loc = barterSign.getSignLocation();
                    return groupService.autoAssignGroup(
                        barterSign.getOwner(), loc.getWorld().getName(),
                        loc.getX(), loc.getY(), loc.getZ()
                    ).thenCompose(optGroup -> {
                        if (optGroup.isPresent() && plugin.getShopGroupRepository() != null) {
                            int groupId = optGroup.get().groupId();
                            return plugin.getShopGroupRepository()
                                .assignShopToGroup(savedDTO.shopId(), groupId)
                                .thenApply(ok -> {
                                    // Cache the group only once the DB holds it, or co-owner
                                    // access differs before and after a restart (#2285)
                                    if (Boolean.TRUE.equals(ok)) {
                                        barterSign.setGroupId(groupId);
                                    } else {
                                        logger.warning("Shop #" + savedDTO.shopId()
                                            + " was not added to group #" + groupId + " - left ungrouped");
                                    }
                                    return savedDTO;
                                });
                        }
                        return java.util.concurrent.CompletableFuture.completedFuture(savedDTO);
                    });
                }
                return java.util.concurrent.CompletableFuture.completedFuture(savedDTO);
            })
            .exceptionally(ex -> {
                logger.error("Failed to persist barter sign: " + ex.getMessage());
                return null;
            });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        if (event.getLine(0).equalsIgnoreCase("[barter]")) {
            try {
                Player player = event.getPlayer();
                Sign sign = (Sign) event.getBlock().getState();

                // Check if sign is already registered
                BarterSign existingSign = barterSigns.get(sign.getBlock().getLocation());
                if (existingSign != null) {
                    logger.debug("Attempted creation of already existing barter sign by " + player.getName());
                    event.setCancelled(true);

                    // If owner, treat as interaction
                    if (existingSign.getOwner().equals(player.getUniqueId())) {
                        logger.debug("Owner attempted recreation - treating as interaction");
                        handleSignInteraction(player, sign, existingSign);
                    }
                    return;
                }

                // Continue with normal creation process for new signs
                if (player.hasPermission("bartershops.create")) {
                    logger.debug("Processing new barter sign creation attempt by " + player.getName());

                    if (qualifySign(sign)) {
                        Container container = findAssociatedContainer(sign);
                        if (container != null && !(container instanceof org.bukkit.block.Chest
                                || container instanceof org.bukkit.block.Barrel)) {
                            // Shulker boxes break to a piston, droppers and dispensers empty to a button
                            player.sendMessage(ChatColor.RED + "Shops can only be made on a chest or barrel.");
                            event.setCancelled(true);
                        } else if (container != null
                                && findSignByContainerBlock(container.getBlock()) != null) {
                            // One container, one shop: a second sign would sell the first shop's stock
                            player.sendMessage(ChatColor.RED + "That container already belongs to a shop.");
                            event.setCancelled(true);
                        } else if (container != null) {
                            createBarterSign(player, sign, container);
                            player.sendMessage(ChatColor.GREEN + "Shop created!");
                        } else {
                            player.sendMessage(ChatColor.RED + "No container found! Place sign on a chest.");
                            event.setCancelled(true);
                        }
                    } else {
                        player.sendMessage(ChatColor.RED + "Invalid location! Place sign on or above a chest.");
                        logger.warning("Invalid shop location attempt by " + player.getName());
                        event.setCancelled(true);
                    }
                } else {
                    player.sendMessage(ChatColor.RED + "You don't have permission to create shops.");
                    logger.warning("Permission denied for shop creation: " + player.getName());
                    event.setCancelled(true);
                }
            } catch (Exception e) {
                logger.error("Error creating barter shop: " + e.getMessage(), e);
                event.setCancelled(true);
            }
        }
    }

    private Container findAssociatedContainer(Sign sign) {
        Block signBlock = sign.getBlock();

        // Check if it's a wall sign
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign) {
            BlockFace attachedFace = ((org.bukkit.block.data.type.WallSign) sign.getBlockData())
                .getFacing().getOppositeFace();
            Block behind = signBlock.getRelative(attachedFace);
            if (behind.getState() instanceof Container) {
                return (Container) behind.getState();
            }
        }

        // Check below for standing signs
        Block below = signBlock.getRelative(BlockFace.DOWN);
        if (below.getState() instanceof Container) {
            return (Container) below.getState();
        }

        return null;
    }

    // ========== Sign Protection Handlers ==========

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignBreak(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        BarterSign barterSign = barterSigns.get(loc);
        if (barterSign == null) return;

        Player player = event.getPlayer();

        // Only owner or admin can break
        if (!barterSign.getOwner().equals(player.getUniqueId())
                && !player.hasPermission("bartershops.admin")) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "You cannot break this shop sign.");
            return;
        }

        // Must be in DELETE mode to break (or admin)
        if (barterSign.getMode() != ShopMode.DELETE
                && !player.hasPermission("bartershops.admin")) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.YELLOW + "Right-click to enter delete mode first.");
            return;
        }

        // Authorized break - cache, container guard AND the DB row. This used to clear the cache
        // only, so every shop deleted this way stayed active in the DB and on the WebUI (#2117).
        // Leave the block to this break event: the game drops the sign (#2880)
        removeBarterSign(loc, false);
        deleteShopRecord(barterSign.getShopId());
        player.sendMessage(ChatColor.GREEN + "Shop removed.");
        logger.info("Shop sign removed by " + player.getName() + " at " + loc);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> barterSigns.containsKey(block.getLocation()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> barterSigns.containsKey(block.getLocation()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            if (barterSigns.containsKey(block.getLocation())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            if (barterSigns.containsKey(block.getLocation())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (barterSigns.containsKey(event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    // ========== Player Session Cleanup ==========

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        signInteraction.cleanupPlayer(event.getPlayer().getUniqueId());
    }

    // ========== Sign Interaction Handlers ==========

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignClick(PlayerInteractEvent event) {
        Block clickedBlock = event.getClickedBlock();
        if (clickedBlock == null || !(clickedBlock.getState() instanceof Sign)) {
            return;
        }

        Player player = event.getPlayer();
        Sign sign = (Sign) clickedBlock.getState();
        BarterSign barterSign = barterSigns.get(clickedBlock.getLocation());

        // Only intercept registered barter signs
        if (barterSign == null) {
            return;
        }

        try {
            event.setCancelled(true);

            if (event.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK) {
                signInteraction.handleLeftClick(player, sign, barterSign, event);
                return;
            }

            signInteraction.handleRightClick(player, sign, barterSign);
        } catch (Exception e) {
            logger.error("Error processing sign interaction: " + e.getMessage(), e);
        }
    }

    // ========== Utility Methods ==========

    private boolean qualifySign(Sign sign) {
        logger.debug("Qualifying sign at location: " + sign.getLocation());
        Block signBlock = sign.getBlock();

        // Wall signs: check block behind (attached face)
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wallSign) {
            BlockFace attachedFace = wallSign.getFacing().getOppositeFace();
            Block behindBlock = signBlock.getRelative(attachedFace);
            if (behindBlock.getState() instanceof Container) {
                return true;
            }
        }

        // Standing signs (or wall sign with no container behind): check block below
        Block belowBlock = signBlock.getRelative(BlockFace.DOWN);
        if (belowBlock.getState() instanceof Container) {
            return true;
        }

        return false;
    }

    private void handleSignInteraction(Player player, Sign sign, BarterSign barterSign) {
        try {
            logger.debug("Delegating sign interaction to SignInteraction handler");
            signInteraction.handleRightClick(player, sign, barterSign);
        } catch (Exception e) {
            logger.error("Error in sign interaction delegation: " + e.getMessage(), e);
        }
    }

    /** Stable ShopContainer UUID for a shop loaded from the database. */
    public static UUID containerUuidFor(int shopId) {
        return UUID.nameUUIDFromBytes(("bartershop:" + shopId).getBytes());
    }

    private void unregisterContainerGuard(BarterSign barterSign) {
        UUID registered = barterSign.getShopContainerWrapper() != null
            ? barterSign.getShopContainerWrapper().getShopId()
            : (barterSign.getShopId() > 0 ? containerUuidFor(barterSign.getShopId()) : null);
        if (registered != null) {
            plugin.getContainerManager().getValidationListener().unregisterContainer(registered);
        }
    }

    /** The REMOVE row of the listing history, written before the shop row goes away (#2902). */
    private java.util.concurrent.CompletableFuture<Void> removalRecorded(int shopId) {
        return plugin.getEconomyCapture() == null
            ? java.util.concurrent.CompletableFuture.completedFuture(null)
            : plugin.getEconomyCapture().shopRemoving(shopId, null);
    }

    /** Deletes a shop's DB row by id and notifies the WebUI webhook on success. */
    public void deleteShopRecord(int shopId) {
        if (shopId <= 0 || plugin.getShopRepository() == null) return;
        removalRecorded(shopId).thenCompose(x -> plugin.getShopRepository().deleteById(shopId)).thenAccept(deleted -> {
            if (deleted) {
                notifyShopWebhook(String.valueOf(shopId));
            } else {
                logger.warning("Shop " + shopId + " was not in the database when its sign was removed");
            }
        }).exceptionally(ex -> {
            logger.warning("DB delete failed for shop " + shopId + ": " + ex.getMessage());
            return null;
        });
    }

    /**
     * Resolves a command argument to a cached shop. Accepts a database shop id ("12"), "x,y,z" in
     * the sender's world, or "world,x,y,z". One lookup for remove/clear/info: clear and info used to
     * read the number as a position in hash order and act on an arbitrary shop (#2117).
     */
    public Optional<Map.Entry<Location, BarterSign>> findShop(String arg, org.bukkit.command.CommandSender sender) {
        if (arg == null || arg.isEmpty()) return Optional.empty();
        if (arg.contains(",")) {
            String[] parts = arg.split(",");
            try {
                String worldName;
                int offset;
                if (parts.length == 4) {
                    worldName = parts[0].trim();
                    offset = 1;
                } else if (parts.length == 3 && sender instanceof Player p) {
                    worldName = p.getWorld().getName();
                    offset = 0;
                } else {
                    return Optional.empty();
                }
                int x = Integer.parseInt(parts[offset].trim());
                int y = Integer.parseInt(parts[offset + 1].trim());
                int z = Integer.parseInt(parts[offset + 2].trim());
                return barterSigns.entrySet().stream()
                    .filter(e -> {
                        Location l = e.getKey();
                        return l.getWorld() != null && l.getWorld().getName().equals(worldName)
                            && l.getBlockX() == x && l.getBlockY() == y && l.getBlockZ() == z;
                    })
                    .findFirst();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        try {
            int shopId = Integer.parseInt(arg.trim());
            return barterSigns.entrySet().stream()
                .filter(e -> e.getValue().getShopId() == shopId)
                .findFirst();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * Loads one shop from the database into the cache, e.g. after /shop debug create, which
     * writes only the row. Without this the shop exists but no command can find it.
     */
    public void hydrateById(int shopId) {
        if (plugin.getShopRepository() == null) return;
        plugin.getShopRepository().findById(shopId).thenAccept(opt -> opt.ifPresent(dto ->
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                Location signLoc = dto.getSignLocation();
                if (signLoc != null && signLoc.getWorld() != null && !barterSigns.containsKey(signLoc)) {
                    if (!hydrateShop(dto, signLoc)) {
                        logger.warning("Shop " + shopId + " has no sign block at " + signLoc + " - not cached");
                    }
                }
            })
        )).exceptionally(ex -> {
            logger.warning("Could not hydrate shop " + shopId + ": " + ex.getMessage());
            return null;
        });
    }

    /**
     * Sets the group on the cached sign for a shop (0 = ungrouped). Group commands wrote only
     * the DB row, so the cached sign kept its old group until restart (#2118).
     */
    public void setShopGroupId(int shopId, int groupId) {
        for (BarterSign sign : barterSigns.values()) {
            if (sign.getShopId() == shopId) {
                sign.setGroupId(groupId);
            }
        }
    }

    /** Ungroups every cached sign in a deleted group, matching the DB unassign (#2118). */
    public void clearGroup(int groupId) {
        if (groupId <= 0) return;
        for (BarterSign sign : barterSigns.values()) {
            if (sign.getGroupId() == groupId) {
                sign.setGroupId(0);
            }
        }
    }

    /**
     * Removes a shop's sign: cache, container guard, and the sign block, which breaks naturally so
     * the sign drops as an item (#2880: it used to become air, and the owner lost the sign).
     * The caller deletes the DB row.
     */
    public void removeBarterSign(Location loc) {
        removeBarterSign(loc, true);
    }

    /**
     * @param breakBlock false inside a BlockBreakEvent: the game breaks the block and drops the sign
     *                   itself. Clearing it here first left nothing to drop (#2880).
     */
    public void removeBarterSign(Location loc, boolean breakBlock) {
        BarterSign barterSign = barterSigns.remove(loc);
        if (barterSign == null) return;

        // Get shop ID for validation unregistration
        // NOTE: Database deletion is handled by the caller (SignInteraction.deleteShopAndSign)
        // This method only handles cache cleanup and validation unregistration
        int shopId = barterSign.getShopId();

        // INTEGRATION POINT 4: Unregister ShopContainer from validation listener.
        // Use the UUID the wrapper was registered under: shops created this session register a
        // random UUID, so re-deriving it from the shop id missed them and leaked the guard (#2117).
        unregisterContainerGuard(barterSign);
        logger.debug("Unregistered shop container validation for shop " + shopId);

        if (!breakBlock) return;

        // Break the sign block naturally so the sign drops, as a normal sign break does (#2880).
        // The PDC goes with the block. FIX: use getState(), not getBlockData(), for the Sign check.
        Block signBlock = loc.getBlock();
        if (signBlock.getType() != Material.AIR && signBlock.getState() instanceof Sign) {
            signBlock.breakNaturally();
            logger.debug("Sign block broken (sign dropped) at " + loc);
        }
    }

    /**
     * Clears all in-memory barter signs.
     * FIX Bug #8df42120: Used by /shop reload to refresh sign cache.
     */
    public void clearSigns() {
        int count = barterSigns.size();
        barterSigns.values().forEach(this::unregisterContainerGuard);
        barterSigns.clear();
        logger.debug("Cleared " + count + " barter signs from memory");
    }

    /**
     * Saves BarterSign configuration to database.
     * Called after owner makes configuration changes (offering, price, payments).
     * Runs asynchronously to avoid blocking the game thread.
     *
     * @param barterSign The BarterSign with updated configuration
     */
    public void saveSignConfiguration(BarterSign barterSign) {
        saveSignConfiguration(barterSign, null);
    }

    /** As {@link #saveSignConfiguration(BarterSign)}, with the player who made the change (#2902). */
    public void saveSignConfiguration(BarterSign barterSign, java.util.UUID changedBy) {
        if (barterSign.getShopId() <= 0) {
            logger.debug("Cannot save config for sign without valid shop ID");
            return;
        }

        configManager.saveSignConfiguration(barterSign, barterSign.getShopId(), changedBy);
    }

    /**
     * Reload a shop from database and update in-memory cache.
     * Used after ownership changes to sync immutable BarterSign.owner field.
     * Handles ShopContainer wrapper lifecycle (unregister old, register new).
     *
     * @param shopId The shop ID to reload
     * @return CompletableFuture with reloaded BarterSign, or null if not found/error
     */
    public java.util.concurrent.CompletableFuture<BarterSign> reloadShopFromDatabase(int shopId) {
        // Step 1 reads the row off the main thread; steps 2-6 touch the sign map and the
        // validation listener's plain HashMaps, so they run on the main thread (#2119)
        return plugin.getShopRepository().findById(shopId)
            .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .thenApplyAsync(row -> applyReloadedRow(shopId, row.orElse(null)), this::runOnMainThread)
            .exceptionally(e -> {
                logger.error("Failed to reload shop " + shopId + " from database", e);
                return null;
            });
    }

    /** Runs a task on the server thread: at once when already there, else on the next tick. */
    private void runOnMainThread(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    /** Steps 2-6 of {@link #reloadShopFromDatabase}: rebuild the cached sign from the fresh row. Main thread. */
    private BarterSign applyReloadedRow(int shopId, ShopDataDTO shopData) {
        try {
            if (shopData == null) {
                logger.warning("Cannot reload shop " + shopId + " - not found in database");
                return null;
            }

            // Step 2: Find old BarterSign by location
            Location signLoc = shopData.getSignLocation();
            if (signLoc == null || signLoc.getWorld() == null) {
                logger.warning("Cannot reload shop " + shopId + " - invalid sign location");
                return null;
            }

            BarterSign oldSign = barterSigns.get(signLoc);
            if (oldSign == null) {
                logger.warning("Cannot reload shop " + shopId + " - sign not in cache at " + signLoc);
                return null;
            }

            // Step 3: Build new BarterSign with updated owner
            BarterSign.Builder builder = new BarterSign.Builder()
                .id(oldSign.getId())
                .owner(shopData.ownerUuid())  // NEW OWNER from database
                .signLocation(signLoc)
                .container(oldSign.getContainer())
                .mode(oldSign.getMode())  // Preserve current mode
                .type(oldSign.getType())
                .signSideDisplayFront(oldSign.getSignSideDisplayFront())
                .signSideDisplayBack(oldSign.getSignSideDisplayBack());

            BarterSign newSign = builder.build();
            newSign.setShopId(shopId);

            // Copy configuration from old sign
            if (oldSign.getItemOffering() != null) {
                newSign.configureStackableShop(oldSign.getItemOffering(), oldSign.getItemOffering().getAmount());
            }
            // After the offer: configureStackableShop sets the flag from the item, and the item rule
            // changed in #2845; the shop keeps the flag it had.
            newSign.setStackable(oldSign.isStackable());
            if (oldSign.getPriceItem() != null) {
                newSign.configurePrice(oldSign.getPriceItem(), oldSign.getPriceAmount());
            }
            for (ItemStack payment : oldSign.getAcceptedPayments()) {
                newSign.addPaymentOption(payment, payment.getAmount());
            }
            newSign.setTypeDetected(oldSign.isTypeDetected());
            newSign.setNonStackMode(oldSign.getStoredNonStackMode());
            // Admin flag and group were dropped here, so a reload demoted admin shops and
            // lost co-owner access. Group comes from the fresh row: a transfer clears it (#2118).
            newSign.setAdmin(oldSign.isAdmin());
            newSign.setGroupId(shopData.groupId() != null ? shopData.groupId() : 0);

            // Step 4: CRITICAL - Unregister old ShopContainer wrapper under the UUID it was
            // registered with (a session-created shop uses a random one, #2117)
            if (oldSign.getShopContainerWrapper() != null) {
                unregisterContainerGuard(oldSign);
            }

            // Step 5: Rebuild ShopContainer wrapper with new BarterSign
            Container container = oldSign.getContainer();
            if (container != null) {
                UUID shopUuid = java.util.UUID.nameUUIDFromBytes(("bartershop:" + newSign.getShopId()).getBytes());
                ShopContainer newContainer = createShopContainerFromBarterSign(newSign, container, shopUuid);
                newSign.setShopContainerWrapper(newContainer);

                // Register new wrapper with validation listener
                plugin.getContainerManager().getValidationListener()
                    .registerContainer(newContainer);
            }

            // Step 6: Update cache
            barterSigns.put(signLoc, newSign);

            logger.info("Reloaded shop " + shopId + " with new owner: " + shopData.ownerUuid());
            return newSign;

        } catch (Exception e) {
            logger.error("Failed to reload shop " + shopId + " from database", e);
            return null;
        }
    }

    /**
     * Creates and registers a ShopContainer wrapper for a BarterSign.
     * Applies appropriate validation rules based on shop type and configuration.
     * Used during shop creation, database hydration, and type detection.
     *
     * UNIFIED: Sets bidirectional reference between BarterSign and ShopContainer
     * so validation can access shop configuration (owner, offerings, payments).
     *
     * @param barterSign The BarterSign to create a container for
     * @param container The Bukkit Container block
     * @param shopUuid The UUID of the shop
     * @return ShopContainer with appropriate validation rules
     */
    private ShopContainer createShopContainerFromBarterSign(BarterSign barterSign, Container container, UUID shopUuid) {
        ShopContainer shopContainer;

        if (barterSign.isTypeDetected()) {
            if (barterSign.isStackable()) {
                // Stackable: use dynamic multi-type validation (offering + payments)
                var allowedTypes = barterSign.getAllowedChestTypes();
                if (!allowedTypes.isEmpty()) {
                    shopContainer = ShopContainerFactory.createStackableMultiTypeLocked(
                        container, shopUuid, allowedTypes
                    );
                } else {
                    shopContainer = ShopContainerFactory.createContainer(container, shopUuid);
                }
            } else {
                // Non-stacking: exact copies only (EXACT) or any single piece (BIN) (#2845)
                shopContainer = ShopContainerFactory.createUnstackableOnly(container, shopUuid);
                shopContainer.clearValidationRules();
                shopContainer.addValidationRule(barterSign.nonStackRule());
            }
        } else {
            // No type detected or no special rules: create base container
            shopContainer = ShopContainerFactory.createContainer(container, shopUuid);
        }

        // UNIFIED: Set bidirectional reference for user-aware validation context
        shopContainer.setBarterSign(barterSign);
        return shopContainer;
    }

    /**
     * Notifies the WebhookNotifier of a shop change after sign creation or removal.
     * Resolves WebhookNotifier lazily from ServiceRegistry.
     */
    public void notifyShopWebhook(String shopId) {
        org.fourz.rvnkcore.service.registry.ServiceRegistry registry = plugin.getServiceRegistry();
        if (registry == null) return;
        org.fourz.rvnkcore.api.webhook.WebhookNotifier notifier =
            registry.getService(org.fourz.rvnkcore.api.webhook.WebhookNotifier.class);
        if (notifier != null) {
            notifier.notifyShopChange(shopId);
        }
    }

    // ========== World Load Listener (multi-world support) ==========

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        String worldName = event.getWorld().getName();
        List<ShopDataDTO> deferred = deferredShops.remove(worldName);

        if (deferred != null && !deferred.isEmpty()) {
            // Startup-deferred path: world was not loaded when loadSignsFromDatabase() ran
            // WorldLoadEvent fires on the main thread — hydrate synchronously
            int loaded = 0;
            int skipped = 0;
            for (ShopDataDTO shop : deferred) {
                Location signLoc = shop.getSignLocation();
                if (signLoc == null || signLoc.getWorld() == null) {
                    skipped++;
                    continue;
                }
                if (hydrateShop(shop, signLoc)) {
                    loaded++;
                } else {
                    skipped++;
                }
            }
            if (loaded > 0 || skipped > 0) {
                logger.info("World '" + worldName + "' loaded: hydrated " + loaded + "/" + deferred.size()
                    + " deferred barter signs" + (skipped > 0 ? " (skipped " + skipped + ")" : ""));
            }
        } else {
            // Runtime path: world was loaded via /world load mid-session (was never deferred at startup).
            // Query the DB live for active shops in this world and hydrate them.
            if (plugin.getShopRepository() == null) return;
            plugin.getShopRepository().findByWorld(worldName).thenAccept(shops -> {
                if (shops.isEmpty()) return;
                Bukkit.getScheduler().runTask(plugin, () -> {
                    int loaded = 0;
                    int skipped = 0;
                    for (ShopDataDTO shop : shops) {
                        Location signLoc = shop.getSignLocation();
                        if (signLoc == null || signLoc.getWorld() == null) {
                            skipped++;
                            continue;
                        }
                        if (!barterSigns.containsKey(signLoc) && hydrateShop(shop, signLoc)) {
                            loaded++;
                        } else {
                            skipped++;
                        }
                    }
                    logger.info("Runtime world load '" + worldName + "': hydrated " + loaded + "/" + shops.size()
                        + " barter signs" + (skipped > 0 ? " (skipped " + skipped + ")" : ""));
                });
            });
        }
    }

    // ========== Admin Cleanup ==========

    /**
     * Lists active shops that cannot be hydrated (orphans).
     * A shop is orphaned if its world is not loaded and not deferred,
     * or if its sign block no longer exists.
     *
     * @return list of orphaned ShopDataDTOs
     */
    public List<ShopDataDTO> findOrphanedShops() {
        if (plugin.getShopRepository() == null) return List.of();

        try {
            List<ShopDataDTO> shops = plugin.getShopRepository().findAllActive().join();
            List<ShopDataDTO> orphans = new ArrayList<>();

            for (ShopDataDTO shop : shops) {
                Location signLoc = shop.getSignLocation();
                if (signLoc == null || signLoc.getWorld() == null) {
                    // World not loaded — check if it's a known deferred world or truly orphaned
                    if (shop.locationWorld() != null && Bukkit.getWorld(shop.locationWorld()) == null) {
                        // World exists in config but not loaded — not orphaned, just deferred
                        continue;
                    }
                    // Null world name or world that doesn't exist at all
                    orphans.add(shop);
                    continue;
                }
                // World is loaded but sign block is gone
                Block block = signLoc.getBlock();
                if (!(block.getState() instanceof Sign)) {
                    orphans.add(shop);
                }
            }
            return orphans;
        } catch (Exception e) {
            logger.error("Failed to scan for orphaned shops", e);
            return List.of();
        }
    }

    /**
     * Deactivates an orphaned shop in the database.
     * @param shopId the shop ID to deactivate
     */
    public void deactivateShop(int shopId) {
        if (plugin.getShopRepository() == null) return;
        removalRecorded(shopId).thenCompose(x -> plugin.getShopRepository().deactivate(shopId))
            .thenRun(() -> logger.info("Deactivated orphaned shop " + shopId))
            .exceptionally(ex -> {
                logger.error("Failed to deactivate shop " + shopId, ex);
                return null;
            });
    }

    /**
     * Gets the count of deferred shops still waiting for their world to load.
     */
    public Map<String, Integer> getDeferredShopCounts() {
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        deferredShops.forEach((world, shops) -> counts.put(world, shops.size()));
        return counts;
    }

    public void cleanup() {
        logger.debug("Cleaning up SignManager - clearing " + barterSigns.size() + " registered signs");
        signInteraction.cleanup();
        HandlerList.unregisterAll(this);
        barterSigns.clear();
        logger.info("SignManager cleanup completed");
    }

    public Map<Location, BarterSign> getBarterSigns() {
        return Collections.unmodifiableMap(barterSigns);
    }

    public SignInteraction getSignInteraction() {
        return signInteraction;
    }

    /**
     * Finds a BarterSign by its associated shop container location.
     * Used to check if a container being broken is part of a barter shop.
     */
    public BarterSign findSignByContainerLocation(Location containerLocation) {
        if (containerLocation == null) return null;

        for (BarterSign sign : barterSigns.values()) {
            Location loc = sign.getContainerLocation();
            if (loc != null && loc.equals(containerLocation)) {
                return sign;
            }
        }
        return null;
    }

    /**
     * Finds the shop owning a container block, checking both halves of a double chest.
     * A shop registers only the half its sign is on; the other half holds half the stock.
     */
    public BarterSign findSignByContainerBlock(Block block) {
        if (block == null) return null;
        BarterSign direct = findSignByContainerLocation(block.getLocation());
        if (direct != null) return direct;
        if (block.getState() instanceof org.bukkit.block.Chest chest
                && chest.getInventory().getHolder() instanceof org.bukkit.block.DoubleChest dc) {
            for (org.bukkit.inventory.InventoryHolder side : new org.bukkit.inventory.InventoryHolder[]{dc.getLeftSide(), dc.getRightSide()}) {
                if (side instanceof Container half) {
                    BarterSign found = findSignByContainerLocation(half.getLocation());
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    /**
     * Stops a non-owner placing a chest beside a shop chest. The new chest would merge into a
     * double chest whose added half is unprotected and receives the shop's payments.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChestPlaceBesideShop(BlockPlaceEvent event) {
        Material type = event.getBlockPlaced().getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) return;
        if (barterSigns.isEmpty()) return;

        Player player = event.getPlayer();
        if (player.hasPermission("bartershops.admin")) return;

        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block neighbour = event.getBlockPlaced().getRelative(face);
            if (neighbour.getType() != type) continue;
            BarterSign shop = findSignByContainerBlock(neighbour);
            if (shop != null && !shop.getOwner().equals(player.getUniqueId())) {
                event.setCancelled(true);
                player.sendMessage(ChatColor.RED + "You can't place a chest next to another player's shop.");
                return;
            }
        }
    }
}
