package org.fourz.BarterShops.data.repository;

import java.sql.Timestamp;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Storage for the economy data capture (fourz/Ravenkaft-Dev#2902): stock readings, failed trade attempts
 * and listing history. Every call runs off the server thread.
 */
public interface IEconomyCaptureRepository {

    /** The last stored stock reading of a shop. */
    record StockReading(int shopId, String itemKey, int quantity, String source, Timestamp readAt) {}

    /** One listing change; a null "before" is a new shop, a null "after" a removed one. */
    record ListingChange(int shopId, String changeType,
                         String offerItemBefore, Integer offerQtyBefore,
                         String offerItemAfter, Integer offerQtyAfter,
                         String offerBefore, String offerAfter,
                         String paymentsBefore, String paymentsAfter,
                         UUID changedBy, Timestamp changedAt) {}

    CompletableFuture<Boolean> insertStockReading(int shopId, String itemKey, int quantity, String source,
                                                  Timestamp readAt);

    CompletableFuture<Optional<StockReading>> lastStockReading(int shopId);

    CompletableFuture<Boolean> insertAttempt(int shopId, UUID player, String itemKey, String reason,
                                             Timestamp attemptedAt);

    CompletableFuture<Boolean> insertListingChange(ListingChange change);

    /** Deletes stock readings and attempts older than the time. Listing history is kept. */
    CompletableFuture<Integer> pruneBefore(Timestamp cutoff);

    /**
     * Sets {@code item_type} on trade rows (active and archive) where it is NULL, from
     * {@code item_stack_data}. A second run finds no NULL row and changes nothing.
     *
     * @return the number of rows changed
     */
    CompletableFuture<Integer> backfillItemTypes();

    /** Row counts: "stock_readings", "trade_attempts", "listing_history". */
    CompletableFuture<Map<String, Integer>> counts();
}
