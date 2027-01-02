package org.fourz.BarterShops.capture;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.data.dto.ShopDataDTO;
import org.fourz.BarterShops.data.repository.IEconomyCaptureRepository;
import org.fourz.BarterShops.data.repository.IEconomyCaptureRepository.ListingChange;
import org.fourz.BarterShops.sign.BarterSign;
import org.fourz.BarterShops.trade.TradeFailureText;
import org.fourz.rvnkcore.util.log.LogManager;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Economy data capture (fourz/Ravenkaft-Dev#2902): what the admin economy page needs and BarterShops
 * did not record. Stock readings, failed trade attempts, listing history.
 *
 * <p>Limits: it never loads a chunk, it does no database work on the server thread, it has no listener
 * and it sends nothing to a player. Every method is safe to call when the capture is off: a failure
 * here never reaches the trade that caused it.</p>
 */
public final class EconomyCapture {

    public static final String SOURCE_TRADE = "TRADE";
    public static final String SOURCE_TIMER = "TIMER";
    public static final String CHANGE_CREATE = "CREATE";
    public static final String CHANGE_UPDATE = "UPDATE";
    public static final String CHANGE_REMOVE = "REMOVE";

    private final BarterShops plugin;
    private final IEconomyCaptureRepository repository;
    private final LogManager logger;
    private final boolean enabled;
    private final long timerMinutes;
    private final int retentionDays;
    private final CaptureRules.AttemptWindow attemptWindow;

    /** The last reading of each shop: item key, quantity, time. Filled from the database on first use. */
    private final Map<Integer, Object[]> lastReading = new ConcurrentHashMap<>();
    private BukkitTask timer;

    public EconomyCapture(BarterShops plugin, IEconomyCaptureRepository repository) {
        this.plugin = plugin;
        this.repository = repository;
        this.logger = LogManager.getInstance(plugin, "EconomyCapture");
        // Code defaults for every key: a server that already has a config.yml does not get new keys (#1563).
        var config = plugin.getConfigManager();
        this.enabled = config.getBoolean("economy-capture.enabled", true);
        this.timerMinutes = Math.max(0, config.getInt("economy-capture.stock-timer-minutes", 15));
        this.retentionDays = Math.max(0, config.getInt("economy-capture.retention-days", 90));
        long windowMinutes = Math.max(0, config.getInt("economy-capture.attempt-window-minutes", 10));
        this.attemptWindow = new CaptureRules.AttemptWindow(windowMinutes * 60_000L);
    }

    public boolean isEnabled() {
        return enabled && repository != null;
    }

    /** Start-up work, all off the server thread: prune, backfill, then the stock timer. */
    public void start() {
        if (!isEnabled()) {
            logger.info("Economy capture is off (economy-capture.enabled)");
            return;
        }
        if (retentionDays > 0) {
            Timestamp cutoff = new Timestamp(System.currentTimeMillis() - retentionDays * CaptureRules.DAY_MS);
            repository.pruneBefore(cutoff).thenAccept(n -> {
                if (n > 0) logger.info("Economy capture: pruned " + n + " rows older than " + retentionDays + " days");
            });
        }
        repository.backfillItemTypes().thenAccept(n ->
            logger.info("Economy capture: item_type backfill set " + n + " trade rows"));
        if (timerMinutes > 0) {
            long ticks = timerMinutes * 60L * 20L;
            // First run after one minute, so the shops are loaded.
            timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this::readLoadedShops, 20L * 60, ticks);
        }
    }

    public void stop() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
    }

    // ── stock ───────────────────────────────────────────────────────────────────────────────────

    /** One reading after a completed trade, from the inventory the trade just changed. */
    public void tradeStock(int shopId, ItemStack offered, Inventory shopInventory) {
        if (!isEnabled() || shopId <= 0 || offered == null || shopInventory == null) return;
        try {
            store(shopId, ItemKeys.of(offered), count(shopInventory, offered), SOURCE_TRADE);
        } catch (RuntimeException e) {
            logger.debug("Economy capture: trade stock reading skipped: " + e.getMessage());
        }
    }

    /**
     * The timer, on the server thread: count the stock of every shop whose chest chunk is ALREADY loaded.
     * It never loads a chunk: a shop in an unloaded chunk is skipped, and so is a chest at a chunk edge
     * whose neighbour chunk is not loaded (a double chest there would load it).
     */
    void readLoadedShops() {
        if (!isEnabled() || plugin.getSignManager() == null) return;
        long now = System.currentTimeMillis();
        attemptWindow.sweep(now);
        List<Object[]> readings = new ArrayList<>();
        for (BarterSign sign : plugin.getSignManager().getBarterSigns().values()) {
            try {
                int shopId = sign.getShopId();
                ItemStack offering = sign.getItemOffering();
                Location at = sign.getContainerLocation();
                if (shopId <= 0 || offering == null || at == null || !loadedAround(at)) continue;
                BlockState state = at.getBlock().getState();
                if (!(state instanceof Container container)) continue;
                readings.add(new Object[] {shopId, ItemKeys.of(offering), count(container.getInventory(), offering)});
            } catch (RuntimeException e) {
                logger.debug("Economy capture: timer skipped a shop: " + e.getMessage());
            }
        }
        for (Object[] r : readings) {
            timerReading((Integer) r[0], (String) r[1], (Integer) r[2], now);
        }
    }

    /** True when the chunk of the block and the chunks of its four neighbours are loaded. */
    static boolean loadedAround(Location at) {
        World world = at.getWorld();
        if (world == null) return false;
        int x = at.getBlockX();
        int z = at.getBlockZ();
        return world.isChunkLoaded(x >> 4, z >> 4)
            && world.isChunkLoaded((x + 1) >> 4, z >> 4) && world.isChunkLoaded((x - 1) >> 4, z >> 4)
            && world.isChunkLoaded(x >> 4, (z + 1) >> 4) && world.isChunkLoaded(x >> 4, (z - 1) >> 4);
    }

    private void timerReading(int shopId, String itemKey, int quantity, long now) {
        Object[] last = lastReading.get(shopId);
        if (last != null) {
            if (CaptureRules.storeTimerReading((String) last[0], (Integer) last[1], (Long) last[2], itemKey,
                    quantity, now)) {
                store(shopId, itemKey, quantity, SOURCE_TIMER);
            }
            return;
        }
        // First time after a start: the last reading is in the database.
        repository.lastStockReading(shopId).thenAccept(stored -> {
            boolean store = stored.isEmpty() || CaptureRules.storeTimerReading(stored.get().itemKey(),
                stored.get().quantity(), stored.get().readAt().getTime(), itemKey, quantity, now);
            if (store) {
                store(shopId, itemKey, quantity, SOURCE_TIMER);
            } else {
                lastReading.putIfAbsent(shopId, new Object[] {stored.get().itemKey(), stored.get().quantity(),
                    stored.get().readAt().getTime()});
            }
        });
    }

    private void store(int shopId, String itemKey, int quantity, String source) {
        long now = System.currentTimeMillis();
        lastReading.put(shopId, new Object[] {itemKey, quantity, now});
        repository.insertStockReading(shopId, itemKey, quantity, source, new Timestamp(now));
    }

    static int count(Inventory inventory, ItemStack item) {
        int count = 0;
        for (ItemStack stack : inventory.getContents()) {
            if (stack != null && stack.isSimilar(item)) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    // ── failed attempts ─────────────────────────────────────────────────────────────────────────

    /** A failed trade, by the message the customer got. OWN_SHOP is not recorded. */
    public void attempt(BarterSign sign, UUID player, String message) {
        if (sign == null) return;
        attempt(sign.getShopId(), player, sign.getItemOffering(), TradeFailureText.reason(message));
    }

    public void attempt(int shopId, UUID player, ItemStack offering, TradeFailureText.Reason reason) {
        if (!isEnabled() || shopId <= 0 || player == null || reason == null
                || reason == TradeFailureText.Reason.OWN_SHOP) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (attemptWindow.first(shopId, player, reason.name(), now)) {
                repository.insertAttempt(shopId, player, ItemKeys.of(offering), reason.name(), new Timestamp(now));
            }
        } catch (RuntimeException e) {
            logger.debug("Economy capture: attempt skipped: " + e.getMessage());
        }
    }

    // ── listing history ─────────────────────────────────────────────────────────────────────────

    /** The one save path of a listing: a row only when the offer or the payments really changed. */
    public void listingSaved(ShopDataDTO before, ShopDataDTO after, UUID changedBy) {
        if (!isEnabled() || after == null || after.shopId() <= 0) return;
        Map<String, String> was = before == null ? Map.of() : before.metadata();
        if (!CaptureRules.listingChanged(was, after.metadata())) return;
        write(after.shopId(), CHANGE_UPDATE, before, after, changedBy);
    }

    public void shopCreated(ShopDataDTO created, UUID changedBy) {
        if (!isEnabled() || created == null || created.shopId() <= 0) return;
        write(created.shopId(), CHANGE_CREATE, null, created, changedBy);
    }

    /**
     * Reads the listing of a shop that is about to be removed and writes the REMOVE row. The caller
     * removes the shop when the returned future completes, so the listing is still there to read.
     */
    public CompletableFuture<Void> shopRemoving(int shopId, UUID changedBy) {
        if (!isEnabled() || shopId <= 0 || plugin.getShopRepository() == null) {
            return CompletableFuture.completedFuture(null);
        }
        return plugin.getShopRepository().findById(shopId)
            .thenAccept(found -> found.ifPresent(shop -> write(shopId, CHANGE_REMOVE, shop, null, changedBy)))
            .exceptionally(e -> {
                logger.debug("Economy capture: remove row skipped for shop " + shopId + ": " + e.getMessage());
                return null;
            });
    }

    private void write(int shopId, String type, ShopDataDTO before, ShopDataDTO after, UUID changedBy) {
        try {
            ItemStack offerBefore = before == null ? null : before.getConfiguredOffering();
            ItemStack offerAfter = after == null ? null : after.getConfiguredOffering();
            repository.insertListingChange(new ListingChange(shopId, type,
                ItemKeys.of(offerBefore), offerBefore == null ? null : offerBefore.getAmount(),
                ItemKeys.of(offerAfter), offerAfter == null ? null : offerAfter.getAmount(),
                before == null ? null : before.metadata().get("shop_config_offering"),
                after == null ? null : after.metadata().get("shop_config_offering"),
                before == null ? null : CaptureRules.paymentsJson(before.metadata()),
                after == null ? null : CaptureRules.paymentsJson(after.metadata()),
                changedBy, new Timestamp(System.currentTimeMillis())));
        } catch (RuntimeException e) {
            logger.debug("Economy capture: listing row skipped for shop " + shopId + ": " + e.getMessage());
        }
    }

    /** The three row counts, for /shop debug. */
    public CompletableFuture<Map<String, Integer>> counts() {
        return repository == null ? CompletableFuture.completedFuture(Map.of()) : repository.counts();
    }
}
