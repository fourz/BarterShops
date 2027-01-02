package org.fourz.BarterShops.data.repository.impl;

import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.config.ConfigManager;
import org.fourz.BarterShops.data.connection.PoolDelegate;
import org.fourz.BarterShops.data.repository.IEconomyCaptureRepository.ListingChange;
import org.fourz.BarterShops.data.repository.IEconomyCaptureRepository.StockReading;
import org.fourz.rvnkcore.config.dto.DatabaseSettingsDTO;
import org.fourz.rvnkcore.data.FallbackTracker;
import org.fourz.rvnkcore.util.log.LogManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The capture tables and their repository on a real SQLite file (fourz/Ravenkaft-Dev#2902): the tables
 * come with the schema, a second start changes nothing, and the backfill is idempotent.
 */
class EconomyCaptureSqliteTest {

    @TempDir
    Path dir;

    private String url;
    private BarterShops plugin;
    private EconomyCaptureRepositoryImpl capture;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(BarterShops.class);
        ConfigManager config = mock(ConfigManager.class);
        DatabaseSettingsDTO settings = mock(DatabaseSettingsDTO.class);
        when(plugin.getConfigManager()).thenReturn(config);
        when(config.getDatabaseSettings()).thenReturn(settings);
        when(settings.isMySQL()).thenReturn(false);
        when(settings.getTablePrefix()).thenReturn("bs_");
        url = "jdbc:sqlite:" + dir.resolve("shops.db");
        capture = new EconomyCaptureRepositoryImpl(provider(), mock(FallbackTracker.class), mock(LogManager.class));
    }

    @AfterEach
    void tearDown() {
        capture.shutdown();
    }

    private ConnectionProviderImpl provider() throws SQLException {
        ConnectionProviderImpl provider = new ConnectionProviderImpl(plugin, mock(LogManager.class));
        provider.initializeWith(new PoolDelegate() {
            @Override public void initialize() { }
            @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(url); }
            @Override public void shutdown() { }
            @Override public String getDatabaseType() { return "sqlite"; }
        });
        return provider;
    }

    private static <T> T get(java.util.concurrent.CompletableFuture<T> f) throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    @Test
    void aSecondStartKeepsTheTablesAndTheirRows() throws Exception {
        assertTrue(get(capture.insertStockReading(3, "DIAMOND", 12, "TRADE", new Timestamp(1000))));
        provider(); // the schema code runs again on the same file
        assertEquals(Map.of("stock_readings", 1, "trade_attempts", 0, "listing_history", 0), get(capture.counts()));
    }

    @Test
    void theLastStockReadingOfAShopIsTheNewest() throws Exception {
        get(capture.insertStockReading(3, "DIAMOND", 12, "TRADE", new Timestamp(1_000)));
        get(capture.insertStockReading(3, "DIAMOND", 9, "TIMER", new Timestamp(2_000)));
        get(capture.insertStockReading(4, "EMERALD", 64, "TIMER", new Timestamp(3_000)));
        StockReading last = get(capture.lastStockReading(3)).orElseThrow();
        assertEquals(9, last.quantity());
        assertEquals("TIMER", last.source());
        assertEquals(2_000, last.readAt().getTime());
        assertTrue(get(capture.lastStockReading(99)).isEmpty());
    }

    @Test
    void pruneRemovesOldReadingsAndAttemptsAndKeepsTheListingHistory() throws Exception {
        UUID player = UUID.randomUUID();
        get(capture.insertStockReading(3, "DIAMOND", 12, "TRADE", new Timestamp(1_000)));
        get(capture.insertStockReading(3, "DIAMOND", 11, "TRADE", new Timestamp(9_000)));
        get(capture.insertAttempt(3, player, "DIAMOND", "OUT_OF_STOCK", new Timestamp(1_000)));
        get(capture.insertAttempt(3, player, "DIAMOND", "OUT_OF_STOCK", new Timestamp(9_000)));
        get(capture.insertListingChange(new ListingChange(3, "CREATE", null, null, null, null, null, null,
            null, null, player, new Timestamp(1_000))));
        assertEquals(2, get(capture.pruneBefore(new Timestamp(5_000))));
        assertEquals(Map.of("stock_readings", 1, "trade_attempts", 1, "listing_history", 1), get(capture.counts()));
    }

    @Test
    void aListingChangeKeepsTheOfferAndThePaymentsOfBothSides() throws Exception {
        UUID by = UUID.randomUUID();
        get(capture.insertListingChange(new ListingChange(3, "UPDATE", "DIAMOND", 1, "DIAMOND", 2,
            "{\"type\":\"DIAMOND\"}", "{\"type\":\"DIAMOND\",\"amount\":2}",
            "{\"price_item\":null,\"price_amount\":4,\"accepted_payments\":null}",
            "{\"price_item\":null,\"price_amount\":5,\"accepted_payments\":null}", by, new Timestamp(7_000))));
        get(capture.insertListingChange(new ListingChange(3, "REMOVE", "DIAMOND", 2, null, null,
            "{\"type\":\"DIAMOND\",\"amount\":2}", null, "{}", null, null, new Timestamp(8_000))));
        try (Connection conn = DriverManager.getConnection(url); Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM bs_listing_history ORDER BY history_id")) {
            assertTrue(rs.next());
            assertEquals("UPDATE", rs.getString("change_type"));
            assertEquals(1, rs.getInt("offer_qty_before"));
            assertEquals(2, rs.getInt("offer_qty_after"));
            assertTrue(rs.getString("payments_before").contains("\"price_amount\":4"));
            assertTrue(rs.getString("payments_after").contains("\"price_amount\":5"));
            assertEquals(by.toString(), rs.getString("changed_by"));
            assertTrue(rs.next());
            assertEquals("REMOVE", rs.getString("change_type"));
            assertNull(rs.getString("offer_item_after"));
            rs.getInt("offer_qty_after");
            assertTrue(rs.wasNull());
            assertNull(rs.getString("changed_by"));
        }
    }

    @Test
    void theBackfillSetsItemTypeOnOldRowsAndASecondRunChangesNothing() throws Exception {
        try (Connection conn = DriverManager.getConnection(url)) {
            insertTrade(conn, "bs_trade_records", "t1", "DIAMOND:3", null);
            insertTrade(conn, "bs_trade_records", "t2", "OAK_LOG:64", null);
            insertTrade(conn, "bs_trade_records", "t3", "EMERALD:1", "EMERALD#0a1b2c3d");
            insertTrade(conn, "bs_trade_records_archive", "t4", "BREAD:5", null);
            insertTrade(conn, "bs_trade_records", "t5", "", null);
        }
        assertEquals(4, get(capture.backfillItemTypes()));
        assertEquals(0, get(capture.backfillItemTypes()), "a second start changes nothing");
        try (Connection conn = DriverManager.getConnection(url)) {
            assertEquals("DIAMOND", itemType(conn, "bs_trade_records", "t1"));
            assertEquals("OAK_LOG", itemType(conn, "bs_trade_records", "t2"));
            assertEquals("EMERALD#0a1b2c3d", itemType(conn, "bs_trade_records", "t3"), "a set value is kept");
            assertEquals("BREAD", itemType(conn, "bs_trade_records_archive", "t4"));
            assertEquals("UNKNOWN", itemType(conn, "bs_trade_records", "t5"));
        }
    }

    private static void insertTrade(Connection conn, String table, String id, String stackData, String itemType)
            throws SQLException {
        try (PreparedStatement s = conn.prepareStatement("INSERT INTO " + table
                + " (transaction_id, shop_id, buyer_uuid, seller_uuid, item_stack_data, quantity, status, item_type, completed_at)"
                + " VALUES (?, 1, ?, ?, ?, 1, 'COMPLETED', ?, '2026-12-01 10:00:00')")) {
            s.setString(1, id);
            s.setString(2, UUID.randomUUID().toString());
            s.setString(3, UUID.randomUUID().toString());
            s.setString(4, stackData);
            s.setString(5, itemType);
            s.executeUpdate();
        }
    }

    private static String itemType(Connection conn, String table, String id) throws SQLException {
        try (PreparedStatement s = conn.prepareStatement("SELECT item_type FROM " + table + " WHERE transaction_id = ?")) {
            s.setString(1, id);
            try (ResultSet rs = s.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }
}
