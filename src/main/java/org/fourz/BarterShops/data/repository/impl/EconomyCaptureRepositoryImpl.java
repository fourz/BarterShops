package org.fourz.BarterShops.data.repository.impl;

import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.capture.ItemKeys;
import org.fourz.BarterShops.data.IConnectionProvider;
import org.fourz.BarterShops.data.repository.IEconomyCaptureRepository;
import org.fourz.rvnkcore.data.FallbackTracker;
import org.fourz.rvnkcore.util.log.LogManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * JDBC storage for the economy data capture (fourz/Ravenkaft-Dev#2902). One worker thread: the writes
 * are small and their order per shop must hold. A failed write is logged and dropped; it never reaches
 * the trade that caused it.
 */
public class EconomyCaptureRepositoryImpl implements IEconomyCaptureRepository {

    private final IConnectionProvider connectionProvider;
    private final FallbackTracker fallbackTracker;
    private final LogManager logger;
    private final ExecutorService executor;

    public EconomyCaptureRepositoryImpl(BarterShops plugin, IConnectionProvider connectionProvider,
                                        FallbackTracker fallbackTracker) {
        this(connectionProvider, fallbackTracker, LogManager.getInstance(plugin, "EconomyCaptureRepository"));
    }

    public EconomyCaptureRepositoryImpl(IConnectionProvider connectionProvider, FallbackTracker fallbackTracker,
                                        LogManager logger) {
        this.connectionProvider = connectionProvider;
        this.fallbackTracker = fallbackTracker;
        this.logger = logger;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "BarterShops-EconomyCapture");
            t.setDaemon(true);
            return t;
        });
    }

    private String t(String baseName) {
        return connectionProvider.table(baseName);
    }

    private <T> CompletableFuture<T> run(String what, T onFailure, SqlCall<T> call) {
        if (fallbackTracker.isInFallbackMode()) {
            return CompletableFuture.completedFuture(onFailure);
        }
        Supplier<T> work = () -> {
            try (Connection conn = connectionProvider.getConnection()) {
                return call.apply(conn);
            } catch (SQLException e) {
                logger.warning("Economy capture: " + what + " failed: " + e.getMessage());
                return onFailure;
            }
        };
        try {
            return CompletableFuture.supplyAsync(work, executor);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // The plugin is shutting down.
            return CompletableFuture.completedFuture(onFailure);
        }
    }

    @FunctionalInterface
    private interface SqlCall<T> {
        T apply(Connection conn) throws SQLException;
    }

    @Override
    public CompletableFuture<Boolean> insertStockReading(int shopId, String itemKey, int quantity, String source,
                                                         Timestamp readAt) {
        return run("stock reading", false, conn -> {
            String sql = "INSERT INTO " + t(ConnectionProviderImpl.TABLE_STOCK_READINGS)
                + " (shop_id, item_key, quantity, source, read_at) VALUES (?, ?, ?, ?, ?)";
            try (PreparedStatement s = conn.prepareStatement(sql)) {
                s.setInt(1, shopId);
                s.setString(2, itemKey);
                s.setInt(3, quantity);
                s.setString(4, source);
                s.setTimestamp(5, readAt);
                return s.executeUpdate() == 1;
            }
        });
    }

    @Override
    public CompletableFuture<Optional<StockReading>> lastStockReading(int shopId) {
        return run("last stock reading", Optional.empty(), conn -> {
            String sql = "SELECT shop_id, item_key, quantity, source, read_at FROM "
                + t(ConnectionProviderImpl.TABLE_STOCK_READINGS)
                + " WHERE shop_id = ? ORDER BY read_at DESC, reading_id DESC LIMIT 1";
            try (PreparedStatement s = conn.prepareStatement(sql)) {
                s.setInt(1, shopId);
                try (ResultSet rs = s.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new StockReading(rs.getInt(1), rs.getString(2), rs.getInt(3),
                        rs.getString(4), rs.getTimestamp(5)));
                }
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> insertAttempt(int shopId, UUID player, String itemKey, String reason,
                                                    Timestamp attemptedAt) {
        return run("trade attempt", false, conn -> {
            String sql = "INSERT INTO " + t(ConnectionProviderImpl.TABLE_TRADE_ATTEMPTS)
                + " (shop_id, player_uuid, item_key, reason, attempted_at) VALUES (?, ?, ?, ?, ?)";
            try (PreparedStatement s = conn.prepareStatement(sql)) {
                s.setInt(1, shopId);
                s.setString(2, player.toString());
                s.setString(3, itemKey);
                s.setString(4, reason);
                s.setTimestamp(5, attemptedAt);
                return s.executeUpdate() == 1;
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> insertListingChange(ListingChange c) {
        return run("listing change", false, conn -> {
            String sql = "INSERT INTO " + t(ConnectionProviderImpl.TABLE_LISTING_HISTORY)
                + " (shop_id, change_type, offer_item_before, offer_qty_before, offer_item_after, offer_qty_after,"
                + " offer_before, offer_after, payments_before, payments_after, changed_by, changed_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            try (PreparedStatement s = conn.prepareStatement(sql)) {
                s.setInt(1, c.shopId());
                s.setString(2, c.changeType());
                s.setString(3, c.offerItemBefore());
                setInt(s, 4, c.offerQtyBefore());
                s.setString(5, c.offerItemAfter());
                setInt(s, 6, c.offerQtyAfter());
                s.setString(7, c.offerBefore());
                s.setString(8, c.offerAfter());
                s.setString(9, c.paymentsBefore());
                s.setString(10, c.paymentsAfter());
                s.setString(11, c.changedBy() == null ? null : c.changedBy().toString());
                s.setTimestamp(12, c.changedAt());
                return s.executeUpdate() == 1;
            }
        });
    }

    private static void setInt(PreparedStatement s, int index, Integer value) throws SQLException {
        if (value == null) {
            s.setNull(index, Types.INTEGER);
        } else {
            s.setInt(index, value);
        }
    }

    @Override
    public CompletableFuture<Integer> pruneBefore(Timestamp cutoff) {
        return run("prune", 0, conn -> {
            int removed = 0;
            String[][] tables = {
                {ConnectionProviderImpl.TABLE_STOCK_READINGS, "read_at"},
                {ConnectionProviderImpl.TABLE_TRADE_ATTEMPTS, "attempted_at"}};
            for (String[] table : tables) {
                try (PreparedStatement s = conn.prepareStatement(
                        "DELETE FROM " + t(table[0]) + " WHERE " + table[1] + " < ?")) {
                    s.setTimestamp(1, cutoff);
                    removed += s.executeUpdate();
                }
            }
            return removed;
        });
    }

    @Override
    public CompletableFuture<Integer> backfillItemTypes() {
        return run("item_type backfill", 0, conn -> {
            int changed = 0;
            for (String base : new String[] {"trade_records", "trade_records_archive"}) {
                String table = t(base);
                List<String[]> rows = new ArrayList<>();
                try (Statement s = conn.createStatement();
                     ResultSet rs = s.executeQuery("SELECT transaction_id, item_stack_data FROM " + table
                         + " WHERE item_type IS NULL")) {
                    while (rs.next()) {
                        rows.add(new String[] {rs.getString(1), rs.getString(2)});
                    }
                }
                if (rows.isEmpty()) continue;
                try (PreparedStatement u = conn.prepareStatement(
                        "UPDATE " + table + " SET item_type = ? WHERE transaction_id = ? AND item_type IS NULL")) {
                    for (String[] row : rows) {
                        u.setString(1, ItemKeys.fromStackData(row[1]));
                        u.setString(2, row[0]);
                        u.addBatch();
                    }
                    for (int n : u.executeBatch()) {
                        if (n > 0 || n == Statement.SUCCESS_NO_INFO) changed++;
                    }
                }
            }
            return changed;
        });
    }

    @Override
    public CompletableFuture<Map<String, Integer>> counts() {
        return run("counts", Map.of(), conn -> {
            Map<String, Integer> out = new LinkedHashMap<>();
            for (String base : new String[] {ConnectionProviderImpl.TABLE_STOCK_READINGS,
                    ConnectionProviderImpl.TABLE_TRADE_ATTEMPTS, ConnectionProviderImpl.TABLE_LISTING_HISTORY}) {
                try (Statement s = conn.createStatement();
                     ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + t(base))) {
                    out.put(base, rs.next() ? rs.getInt(1) : 0);
                }
            }
            return out;
        });
    }

    public void shutdown() {
        executor.shutdown();
    }
}
