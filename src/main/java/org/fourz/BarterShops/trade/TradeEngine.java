package org.fourz.BarterShops.trade;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.fourz.BarterShops.BarterShops;
import org.fourz.rvnkcore.data.FallbackTracker;
import org.fourz.BarterShops.data.dto.TradeRecordDTO;
import org.fourz.BarterShops.service.ITradeService.TradeResultDTO;
import org.fourz.BarterShops.service.ITransactionLogger;
import org.fourz.BarterShops.sign.BarterSign;
import org.fourz.rvnkcore.api.webhook.WebhookNotifier;
import org.fourz.rvnkcore.service.registry.ServiceRegistry;
import org.fourz.rvnkcore.util.log.LogManager;

import org.fourz.BarterShops.service.impl.TradeServiceImpl;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Core trade transaction engine for BarterShops.
 * Handles trade initiation, validation, execution, and logging.
 */
public class TradeEngine {

    private final BarterShops plugin;
    private final LogManager logger;
    private final TradeValidator validator;
    private final FallbackTracker fallbackTracker;
    private ServiceRegistry serviceRegistry;

    /** Active trade sessions by session ID */
    private final Map<String, TradeSession> activeSessions = new ConcurrentHashMap<>();

    /** Active sessions by player UUID (one session per player) */
    private final Map<UUID, String> playerSessions = new ConcurrentHashMap<>();

    public TradeEngine(BarterShops plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "TradeEngine");
        this.validator = new TradeValidator(plugin);
        this.fallbackTracker = new FallbackTracker(
                plugin.getConfigManager().getInt("database.max-failures", 3),
                plugin.getConfigManager().getLong("database.recovery-time-ms", 30000L),
                LogManager.getInstance(plugin, "FallbackTracker"));
    }

    /**
     * Sets the ServiceRegistry for webhook notification on trade completions.
     * Called after RVNKCore registration since TradeEngine is constructed earlier.
     *
     * @param serviceRegistry The RVNKCore ServiceRegistry
     */
    public void setServiceRegistry(ServiceRegistry serviceRegistry) {
        this.serviceRegistry = serviceRegistry;
    }

    /**
     * Initiates a new trade session for a player at a shop.
     *
     * @param buyer The buying player
     * @param shop The shop to trade with
     * @return The created trade session, or empty if failed
     */
    public Optional<TradeSession> initiateTrade(Player buyer, BarterSign shop) {
        if (buyer == null || shop == null) {
            logger.warning("Cannot initiate trade: null buyer or shop");
            return Optional.empty();
        }

        // Check if player already has an active session
        String existingSession = playerSessions.get(buyer.getUniqueId());
        if (existingSession != null) {
            TradeSession existing = activeSessions.get(existingSession);
            if (existing != null && existing.isActive()) {
                logger.debug("Player already has active trade session");
                return Optional.of(existing);
            }
            // Clean up expired session
            cancelSession(existingSession);
        }

        // Prevent owner from trading with own shop
        if (shop.getOwner().equals(buyer.getUniqueId())) {
            logger.debug("Owner cannot trade with own shop");
            return Optional.empty();
        }

        // Create new session
        TradeSession session = new TradeSession(buyer.getUniqueId(), shop);
        activeSessions.put(session.getSessionId(), session);
        playerSessions.put(buyer.getUniqueId(), session.getSessionId());

        logger.debug("Trade session created: " + session.getSessionId() +
                " for player " + buyer.getName());

        return Optional.of(session);
    }

    /**
     * Gets an active trade session by ID.
     */
    public Optional<TradeSession> getSession(String sessionId) {
        TradeSession session = activeSessions.get(sessionId);
        if (session == null) return Optional.empty();

        // Check expiration
        if (session.isExpired()) {
            cancelSession(sessionId);
            return Optional.empty();
        }

        return Optional.of(session);
    }

    /**
     * Gets a player's active trade session.
     */
    public Optional<TradeSession> getPlayerSession(UUID playerUuid) {
        String sessionId = playerSessions.get(playerUuid);
        if (sessionId == null) return Optional.empty();
        return getSession(sessionId);
    }

    /**
     * Validates and executes a trade.
     *
     * @param sessionId The session ID to execute
     * @return CompletableFuture with the trade result
     */
    public CompletableFuture<TradeResultDTO> executeTrade(String sessionId) {
        // Validate and exchange on the main thread, same as executeDirectTrade. This ran in
        // supplyAsync: two buyers confirming against one stock could both validate and both
        // be paid out, and an async snapshot restore could overwrite a player's inventory (#2116).
        CompletableFuture<TradeResultDTO> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                future.complete(executeSessionTrade(sessionId));
            } catch (Exception ex) {
                logger.error("Trade execution failed: " + ex.getMessage());
                fallbackTracker.recordFailure("Trade execution: " + ex.getMessage());
                future.complete(TradeResultDTO.failure("Internal error: " + ex.getMessage()));
            }
        });
        return future;
    }

    private TradeResultDTO executeSessionTrade(String sessionId) {
        TradeSession session = activeSessions.get(sessionId);
        if (session == null) {
            return TradeResultDTO.failure("Trade session not found");
        }

        if (session.isExpired()) {
            cancelSession(sessionId);
            return TradeResultDTO.failure("Trade session expired");
        }

        // Get buyer player
        Player buyer = Bukkit.getPlayer(session.getBuyerUuid());
        if (buyer == null || !buyer.isOnline()) {
            session.setState(TradeSession.TradeState.FAILED);
            return TradeResultDTO.failure("Buyer is not online");
        }

        // Validate the trade
        session.setState(TradeSession.TradeState.VALIDATING);
        TradeValidator.ValidationResult validation = validator.validate(session, buyer);

        if (!validation.valid()) {
            session.setState(TradeSession.TradeState.FAILED);
            String errors = String.join(", ", validation.errors());
            return TradeResultDTO.failure("Validation failed: " + errors);
        }

        // Execute the item exchange
        session.setState(TradeSession.TradeState.PROCESSING);
        return executeItemExchange(session, buyer, TradeSource.GUI_CONFIRMATION);
    }

    /**
     * Executes a direct trade without creating a session.
     * Used for auto-exchange features (instant purchase, deposit, withdrawal).
     * Bypasses GUI confirmation and trade session management.
     *
     * @param buyer The buying player
     * @param shop The shop to trade with
     * @param offering Item being offered by shop
     * @param offeredQty Quantity of offering
     * @param payment Payment item from buyer
     * @param paymentQty Payment amount
     * @param source Trade source (instant, deposit, withdrawal)
     * @return CompletableFuture with the trade result
     */
    public CompletableFuture<TradeResultDTO> executeDirectTrade(
        Player buyer,
        BarterSign shop,
        ItemStack offering,
        int offeredQty,
        ItemStack payment,
        int paymentQty,
        TradeSource source
    ) {
        return executeDirectTrade(buyer, shop, offering, offeredQty, payment, paymentQty, source, null);
    }

    /**
     * Executes a direct trade with a pre-resolved shop inventory.
     * Use this overload when calling from the main thread — pass the inventory resolved there
     * to avoid Paper's async double-chest adjacency detection issue.
     *
     * @param preResolvedShopInv Inventory resolved on the main thread, or null to auto-resolve.
     */
    public CompletableFuture<TradeResultDTO> executeDirectTrade(
        Player buyer,
        BarterSign shop,
        ItemStack offering,
        int offeredQty,
        ItemStack payment,
        int paymentQty,
        TradeSource source,
        Inventory preResolvedShopInv
    ) {
        // Run all inventory operations on the main thread — Bukkit inventory APIs are not
        // thread-safe from ForkJoinPool (supplyAsync) threads. Using runTask guarantees that
        // getInventory(), removeItems(), and giveItems() execute on the server tick thread.
        CompletableFuture<TradeResultDTO> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                if (buyer == null || shop == null) {
                    future.complete(TradeResultDTO.failure("Invalid trade parameters"));
                    return;
                }

                // Prevent owner from trading with own shop
                if (shop.getOwner().equals(buyer.getUniqueId())) {
                    future.complete(TradeResultDTO.failure("Cannot trade with own shop"));
                    return;
                }

                // Create temporary session for validation and execution
                TradeSession tempSession = new TradeSession(buyer.getUniqueId(), shop);
                tempSession.setOfferedItem(offering, offeredQty);
                tempSession.setRequestedItem(payment, paymentQty);
                if (preResolvedShopInv != null) {
                    tempSession.setPreResolvedShopInventory(preResolvedShopInv);
                }

                // Validate the trade
                tempSession.setState(TradeSession.TradeState.VALIDATING);
                TradeValidator.ValidationResult validation = validator.validate(tempSession, buyer);

                if (!validation.valid()) {
                    tempSession.setState(TradeSession.TradeState.FAILED);
                    String errors = String.join(", ", validation.errors());
                    future.complete(TradeResultDTO.failure(errors));
                    return;
                }

                // Execute the item exchange
                tempSession.setState(TradeSession.TradeState.PROCESSING);
                future.complete(executeItemExchange(tempSession, buyer, source));
            } catch (Exception ex) {
                logger.error("Direct trade execution failed: " + ex.getMessage());
                fallbackTracker.recordFailure("Direct trade: " + ex.getMessage());
                future.complete(TradeResultDTO.failure("Internal error: " + ex.getMessage()));
            }
        });
        return future;
    }

    /**
     * Executes the actual item exchange between buyer and shop.
     * Implements full transaction safety with snapshots and rollback on any failure.
     *
     * @param session Trade session containing trade details
     * @param buyer The buying player
     * @param source Trade source for logging (GUI, instant, deposit, withdrawal)
     */
    private TradeResultDTO executeItemExchange(TradeSession session, Player buyer, TradeSource source) {
        BarterSign shop = session.getShop();
        ItemStack offered = session.getOfferedItem();
        int offeredQty = session.getOfferedQuantity();
        ItemStack requested = session.getRequestedItem();
        int requestedQty = session.getRequestedQuantity();

        // Step 1: Resolve shop inventory.
        // Use pre-resolved inventory from session if available — this is set by callers that
        // obtain the inventory on the main thread (e.g. handlePaymentDeposit). This avoids
        // Paper's CraftChest.getInventory() adjacency check running on an async ForkJoinPool
        // thread, which can fail to detect double chests and return only 27 slots instead of 54.
        Inventory shopInv = session.getPreResolvedShopInventory();
        if (shopInv == null) {
            org.fourz.BarterShops.container.ShopContainer wrapper = shop.getShopContainerWrapper();
            if (wrapper != null) {
                shopInv = wrapper.getInventory();
            } else if (shop.getShopContainer() != null) {
                shopInv = shop.getShopContainer().getInventory();
            }
        }

        // Step 1b: Create snapshots BEFORE any modifications
        InventorySnapshot buyerSnapshot = new InventorySnapshot(buyer.getInventory());
        InventorySnapshot shopSnapshot = shopInv != null ? new InventorySnapshot(shopInv) : null;

        try {
            // Step 2: Remove payment from buyer
            if (requested != null && requestedQty > 0) {
                if (!removeItems(buyer.getInventory(), requested, requestedQty)) {
                    throw new TradeException("Failed to take payment from buyer");
                }
            }

            // Step 3: Remove items from shop container (if not admin shop)
            if (shopInv != null && offered != null) {
                if (!removeItems(shopInv, offered, offeredQty)) {
                    throw new TradeException("Shop out of stock");
                }

                // Step 4: Add payment to shop container
                if (requested != null && requestedQty > 0) {
                    int givenPayment = giveItems(shopInv, requested, requestedQty);
                    if (givenPayment < requestedQty) {
                        // Shop inventory too full to hold payment - this is a critical error
                        throw new TradeException("Shop inventory full - cannot accept payment");
                    }
                }
            }

            // Step 5: Give items to buyer (with overflow handling)
            int givenQty = 0;
            if (offered != null && offeredQty > 0) {
                givenQty = giveItems(buyer.getInventory(), offered, offeredQty);

                // Handle overflow: World.dropItem() requires main thread — schedule it
                if (givenQty < offeredQty) {
                    final int overflow = offeredQty - givenQty;
                    final ItemStack dropItem = offered.clone();
                    final org.bukkit.Location dropLoc = buyer.getLocation().clone();
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        dropItems(dropLoc, dropItem, overflow);
                        buyer.sendMessage(ChatColor.YELLOW + "! " + overflow +
                            (overflow == 1 ? " item" : " items") + " dropped at your feet - inventory full");
                    });
                    logger.debug("Scheduled drop of " + overflow + " overflow items for " + buyer.getName());
                }
            }

            // Step 6: Log successful trade
            session.setState(TradeSession.TradeState.COMPLETED);
            String transactionId = UUID.randomUUID().toString();
            logTrade(session, transactionId, source);
            captureStock(shop, offered, shopInv);

            // Step 7: Cleanup session
            cleanupSession(session.getSessionId());

            logger.info("Trade completed (" + source + "): " + transactionId + " for " + buyer.getName());
            fallbackTracker.recordSuccess();

            return TradeResultDTO.success(transactionId);

        } catch (TradeException e) {
            // Transaction failed: ROLLBACK both inventories (wrapper-aware)
            // An expected outcome (out of stock, full chest, payment missing), not a fault (#2822).
            logger.warning("Trade failed, rolling back: " + e.getMessage());
            buyerSnapshot.restore(buyer.getInventory());
            if (shopSnapshot != null && shopInv != null) {
                shopSnapshot.restore(shopInv);
            }

            session.setState(TradeSession.TradeState.FAILED);
            cleanupSession(session.getSessionId());

            return TradeResultDTO.failure("Trade failed and rolled back: " + e.getMessage());

        } catch (Exception e) {
            // Unexpected exception: ROLLBACK both inventories (wrapper-aware)
            logger.error("Unexpected error during trade execution: " + e.getMessage());
            buyerSnapshot.restore(buyer.getInventory());
            if (shopSnapshot != null && shopInv != null) {
                shopSnapshot.restore(shopInv);
            }

            session.setState(TradeSession.TradeState.FAILED);
            cleanupSession(session.getSessionId());

            return TradeResultDTO.failure("Trade failed: " + e.getMessage());
        }
    }

    /**
     * Removes items from an inventory.
     */
    private boolean removeItems(Inventory inventory, ItemStack item, int amount) {
        if (inventory == null || item == null || amount <= 0) return true;

        int remaining = amount;
        ItemStack[] contents = inventory.getContents();

        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack != null && stack.isSimilar(item)) {
                int take = Math.min(remaining, stack.getAmount());
                if (take >= stack.getAmount()) {
                    inventory.setItem(i, null);
                } else {
                    stack.setAmount(stack.getAmount() - take);
                    inventory.setItem(i, stack);
                }
                remaining -= take;
            }
        }

        return remaining == 0;
    }

    /**
     * Gives items to an inventory.
     * Returns the number of items actually added (may be less if inventory is full).
     */
    private int giveItems(Inventory inventory, ItemStack item, int amount) {
        if (inventory == null || item == null || amount <= 0) return 0;

        int remaining = amount;
        int maxStack = item.getMaxStackSize();
        int given = 0;

        while (remaining > 0) {
            ItemStack toGive = item.clone();
            toGive.setAmount(Math.min(remaining, maxStack));

            // Check if inventory has space
            java.util.HashMap<Integer, ItemStack> failed = inventory.addItem(toGive);
            int added = toGive.getAmount() - failed.values().stream()
                .mapToInt(ItemStack::getAmount)
                .sum();

            given += added;
            remaining -= added;

            // If items were rejected, inventory is full
            if (added == 0) break;
        }

        return given;
    }

    /**
     * Drops items at a location (useful when inventory is full).
     * Respects max stack size by splitting into multiple drops if needed.
     */
    private void dropItems(org.bukkit.Location location, ItemStack item, int amount) {
        if (location == null || item == null || amount <= 0) return;

        int maxStack = item.getMaxStackSize();
        while (amount > 0) {
            int dropAmount = Math.min(amount, maxStack);
            ItemStack toDrop = item.clone();
            toDrop.setAmount(dropAmount);
            location.getWorld().dropItem(location, toDrop);
            amount -= dropAmount;
        }
    }

    /**
     * Logs a completed trade to the repository.
     *
     * @param session Trade session
     * @param transactionId Transaction ID
     * @param source Trade source for analytics
     */
    private void logTrade(TradeSession session, String transactionId, TradeSource source) {
        // Build trade record DTO
        int shopId = session.getShop().getShopId();
        TradeRecordDTO record = TradeRecordDTO.builder()
                .transactionId(transactionId)
                .shopId(shopId)
                .buyerUuid(session.getBuyerUuid())
                .sellerUuid(session.getSellerUuid())
                .itemStackData(serializeItem(session.getOfferedItem()))
                // The key the economy data counts by: the material, plus a hash when the item has meta (#2902)
                .itemType(org.fourz.BarterShops.capture.ItemKeys.of(session.getOfferedItem()))
                .quantity(session.getOfferedQuantity())
                .currencyMaterial(session.getRequestedItem() != null ?
                        session.getRequestedItem().getType().name() : null)
                .pricePaid(session.getRequestedQuantity())
                .tradeSource(source != null ? source.name() : "UNKNOWN")
                .build();

        String shopIdStr = String.valueOf(shopId);

        // Persist via TradeServiceImpl if available
        TradeServiceImpl tradeService = plugin.getTradeService();
        if (tradeService != null) {
            tradeService.saveTrade(record)
                .thenAccept(saved -> {
                    ITransactionLogger txLogger = plugin.getTransactionLogger();
                    if (txLogger != null) txLogger.log(saved);
                    notifyWebhook(shopIdStr);
                })
                .exceptionally(ex -> {
                    logger.error("Failed to persist trade record: " + ex.getMessage());
                    return null;
                });
        } else {
            logger.debug("Trade logged (no persistence - TradeServiceImpl not available): " + transactionId);
            notifyWebhook(shopIdStr);
        }
    }

    /** One stock reading after a completed trade, from the inventory the trade just changed (#2902). */
    private void captureStock(BarterSign shop, ItemStack offered, Inventory shopInv) {
        org.fourz.BarterShops.capture.EconomyCapture capture = plugin.getEconomyCapture();
        if (capture != null && shop != null) {
            capture.tradeStock(shop.getShopId(), offered, shopInv);
        }
    }

    /**
     * Serializes an ItemStack to string for storage.
     */
    private String serializeItem(ItemStack item) {
        if (item == null) return null;
        // Simple serialization - can be enhanced with NBT
        return item.getType().name() + ":" + item.getAmount();
    }

    /**
     * Cancels a trade session.
     */
    public void cancelSession(String sessionId) {
        TradeSession session = activeSessions.remove(sessionId);
        if (session != null) {
            session.setState(TradeSession.TradeState.CANCELLED);
            playerSessions.remove(session.getBuyerUuid());
            logger.debug("Trade session cancelled: " + sessionId);
        }
    }

    /**
     * Cleans up a completed session.
     */
    private void cleanupSession(String sessionId) {
        TradeSession session = activeSessions.remove(sessionId);
        if (session != null) {
            playerSessions.remove(session.getBuyerUuid());
        }
    }

    /**
     * Cancels all sessions for a player.
     */
    public void cancelPlayerSessions(UUID playerUuid) {
        String sessionId = playerSessions.remove(playerUuid);
        if (sessionId != null) {
            cancelSession(sessionId);
        }
    }

    /**
     * Invalidate all active trade sessions for a shop.
     * Used when shop ownership changes to prevent old owner from completing trades.
     *
     * @param shopId The shop ID
     * @return Number of sessions invalidated
     */
    public int invalidateSessionsForShop(int shopId) {
        int invalidated = 0;

        // Find all sessions for this shop
        java.util.List<String> sessionsToRemove = new java.util.ArrayList<>();
        for (Map.Entry<String, TradeSession> entry : activeSessions.entrySet()) {
            TradeSession session = entry.getValue();
            if (session.getShop() != null && session.getShop().getShopId() == shopId) {
                sessionsToRemove.add(entry.getKey());

                // Notify player
                UUID playerId = session.getBuyerUuid();
                Player player = Bukkit.getPlayer(playerId);
                if (player != null) {
                    player.sendMessage(org.bukkit.ChatColor.YELLOW + "⚠ Shop ownership changed - trade cancelled");
                }
            }
        }

        // Remove sessions
        for (String sessionId : sessionsToRemove) {
            activeSessions.remove(sessionId);
            playerSessions.entrySet().removeIf(e -> e.getValue().equals(sessionId));
            invalidated++;
        }

        logger.info("Invalidated " + invalidated + " active trade sessions for shop " + shopId);
        return invalidated;
    }

    /**
     * Executes a withdrawal trade: takes payment from the buyer and deposits it into
     * the shop chest. Does NOT deliver the offering to the buyer — the buyer has already
     * received it by taking it directly from the chest (the Bukkit event handled delivery).
     *
     * <p>This is the correct execution path for {@link TradeSource#WITHDRAWAL_EXCHANGE}.
     * Using {@link #executeDirectTrade} for withdrawal would double-deliver the offering
     * (once via the event, once via Step 5 of {@link #executeItemExchange}).
     *
     * @param buyer       The buying player
     * @param shop        The shop being traded with
     * @param offering    The offering item (used for trade logging only)
     * @param offeredQty  The quantity taken (used for logging only)
     * @param payment     Payment item the buyer owes
     * @param paymentQty  Total payment quantity
     * @param source      Trade source
     * @return CompletableFuture with the trade result
     */
    public CompletableFuture<TradeResultDTO> executeWithdrawalTrade(
        Player buyer,
        BarterSign shop,
        ItemStack offering,
        int offeredQty,
        ItemStack payment,
        int paymentQty,
        TradeSource source
    ) {
        // Run all inventory operations on the main thread (same rationale as executeDirectTrade).
        CompletableFuture<TradeResultDTO> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            // Declare before try so catch blocks can roll back if needed.
            Inventory shopInv = null;
            InventorySnapshot buyerSnapshot = null;
            InventorySnapshot shopSnapshot = null;
            TradeSession tempSession = null;
            try {
                if (buyer == null || shop == null) {
                    future.complete(TradeResultDTO.failure("Invalid trade parameters"));
                    return;
                }
                if (shop.getOwner().equals(buyer.getUniqueId())) {
                    future.complete(TradeResultDTO.failure("Cannot trade with own shop"));
                    return;
                }

                // Resolve shop inventory (wrapper-aware, same pattern as executeItemExchange)
                org.fourz.BarterShops.container.ShopContainer wrapper = shop.getShopContainerWrapper();
                if (wrapper != null) {
                    shopInv = wrapper.getInventory();
                } else if (shop.getShopContainer() != null) {
                    shopInv = shop.getShopContainer().getInventory();
                }

                buyerSnapshot = new InventorySnapshot(buyer.getInventory());
                shopSnapshot = shopInv != null ? new InventorySnapshot(shopInv) : null;

                tempSession = new TradeSession(buyer.getUniqueId(), shop);
                tempSession.setOfferedItem(offering, offeredQty);
                tempSession.setRequestedItem(payment, paymentQty);
                tempSession.setState(TradeSession.TradeState.PROCESSING);

                // Step 1: Remove payment from buyer
                if (payment != null && paymentQty > 0) {
                    if (!removeItems(buyer.getInventory(), payment, paymentQty)) {
                        throw new TradeException("Insufficient payment");
                    }
                }

                // Step 2: Deposit payment into shop chest
                if (shopInv != null && payment != null && paymentQty > 0) {
                    int deposited = giveItems(shopInv, payment, paymentQty);
                    if (deposited < paymentQty) {
                        throw new TradeException("Shop inventory full - cannot accept payment");
                    }
                }

                // Log and complete
                tempSession.setState(TradeSession.TradeState.COMPLETED);
                String transactionId = UUID.randomUUID().toString();
                logTrade(tempSession, transactionId, source);
                captureStock(shop, offering, shopInv);
                fallbackTracker.recordSuccess();
                logger.info("Withdrawal trade completed (" + source + "): " + transactionId + " for " + buyer.getName());
                future.complete(TradeResultDTO.success(transactionId));

            } catch (TradeException e) {
                logger.error("Withdrawal trade failed, rolling back: " + e.getMessage());
                if (buyerSnapshot != null) buyerSnapshot.restore(buyer.getInventory());
                if (shopSnapshot != null && shopInv != null) shopSnapshot.restore(shopInv);
                if (tempSession != null) tempSession.setState(TradeSession.TradeState.FAILED);
                future.complete(TradeResultDTO.failure(e.getMessage()));

            } catch (Exception e) {
                logger.error("Unexpected error in withdrawal trade: " + e.getMessage());
                if (buyerSnapshot != null) buyerSnapshot.restore(buyer.getInventory());
                if (shopSnapshot != null && shopInv != null) shopSnapshot.restore(shopInv);
                if (tempSession != null) tempSession.setState(TradeSession.TradeState.FAILED);
                fallbackTracker.recordFailure("Withdrawal trade: " + e.getMessage());
                future.complete(TradeResultDTO.failure("Internal error: " + e.getMessage()));
            }
        });
        return future;
    }

    /**
     * Gets the trade validator.
     */
    public TradeValidator getValidator() {
        return validator;
    }

    /**
     * Gets the fallback tracker.
     */
    public FallbackTracker getFallbackTracker() {
        return fallbackTracker;
    }

    /**
     * Checks if in fallback mode.
     */
    public boolean isInFallbackMode() {
        return fallbackTracker.isInFallbackMode();
    }

    /**
     * Gets count of active sessions.
     */
    public int getActiveSessionCount() {
        return activeSessions.size();
    }

    /**
     * Cleans up expired sessions.
     */
    public void cleanupExpiredSessions() {
        activeSessions.entrySet().removeIf(entry -> {
            if (entry.getValue().isExpired()) {
                playerSessions.remove(entry.getValue().getBuyerUuid());
                logger.debug("Cleaned up expired session: " + entry.getKey());
                return true;
            }
            return false;
        });
    }

    /**
     * Notifies the webhook of a trade completion if configured.
     * Uses the dedicated trade_complete event type with its own debounce,
     * independent of shop CRUD events.
     *
     * @param shopId The ID of the shop where the trade occurred
     */
    private void notifyWebhook(String shopId) {
        if (serviceRegistry == null) return;
        WebhookNotifier notifier = serviceRegistry.getService(WebhookNotifier.class);
        if (notifier != null) {
            notifier.notifyTradeComplete(shopId);
        }
    }

    /**
     * Shuts down the trade engine.
     */
    public void shutdown() {
        logger.info("Shutting down TradeEngine...");
        // Cancel all active sessions
        activeSessions.keySet().forEach(this::cancelSession);
        activeSessions.clear();
        playerSessions.clear();
        logger.info("TradeEngine shutdown complete");
    }
}
