package org.fourz.BarterShops.data.repository.impl;

import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.data.IConnectionProvider;
import org.fourz.BarterShops.data.connection.PoolDelegate;
import org.fourz.BarterShops.data.connection.SharedPoolDelegate;
import org.fourz.BarterShops.data.connection.StandalonePoolDelegate;
import org.fourz.rvnkcore.util.log.LogManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;

/**
 * IConnectionProvider dispatcher — reads database.mode and delegates pool
 * lifecycle to SharedPoolDelegate (borrow RVNKCore pool) or StandalonePoolDelegate
 * (own shaded HikariCP). All schema/migration logic lives here.
 */
public class ConnectionProviderImpl implements IConnectionProvider {

    private final BarterShops plugin;
    private final LogManager logger;
    private final String databaseType;
    private final String tablePrefix;
    private PoolDelegate delegate;

    // Table name constants (base names without prefix)
    private static final String TABLE_SHOPS = "shops";
    private static final String TABLE_TRADE_RECORDS = "trade_records";
    private static final String TABLE_TRADE_RECORDS_ARCHIVE = "trade_records_archive";
    private static final String TABLE_SHOP_METADATA = "shop_metadata";
    private static final String TABLE_SHOP_RATINGS = "shop_ratings";
    private static final String TABLE_TRADE_DAILY_SUMMARY  = "trade_daily_summary";
    private static final String TABLE_TRADE_MONTHLY_SUMMARY = "trade_monthly_summary";
    private static final String TABLE_SHOP_GROUPS = "shop_groups";
    private static final String TABLE_SHOP_GROUP_MEMBERS = "shop_group_members";
    /** Economy data capture (fourz/Ravenkaft-Dev#2902). Per server: a shop id means nothing on another server. */
    public static final String TABLE_STOCK_READINGS = "stock_readings";
    public static final String TABLE_TRADE_ATTEMPTS = "trade_attempts";
    public static final String TABLE_LISTING_HISTORY = "listing_history";

    public ConnectionProviderImpl(BarterShops plugin) {
        this(plugin, LogManager.getInstance(plugin, "ConnectionProvider"));
    }

    public ConnectionProviderImpl(BarterShops plugin, LogManager logger) {
        this.plugin = plugin;
        this.logger = logger;
        var settings = plugin.getConfigManager().getDatabaseSettings();
        this.databaseType = settings.isMySQL() ? "mysql" : "sqlite";
        this.tablePrefix = settings.getTablePrefix();
        if (tablePrefix != null && !tablePrefix.isEmpty()) {
            logger.debug("Using table prefix: " + tablePrefix);
        }
    }

    public void initialize() throws SQLException {
        String mode = plugin.getConfigManager().getDatabaseMode();
        logger.debug("Initializing database layer (mode=" + mode + ", type=" + databaseType + ")");
        PoolDelegate pool;
        if ("shared".equalsIgnoreCase(mode)) {
            try {
                pool = new SharedPoolDelegate(plugin);
                pool.initialize();
            } catch (NoClassDefFoundError e) {
                throw new IllegalStateException(
                    "database.mode=shared but RVNKCore classes are not on the classpath: " + e.getMessage());
            }
        } else {
            pool = new StandalonePoolDelegate(plugin);
            pool.initialize();
        }
        initializeWith(pool);
    }

    /** Adopts an initialized pool and builds the schema for that pool's dialect. */
    void initializeWith(PoolDelegate pool) throws SQLException {
        delegate = pool;
        createSchema();
        logger.debug("Database layer ready");
    }

    private void createSchema() throws SQLException {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {

            if (isMySql()) {
                createMySQLSchema(stmt);
            } else {
                createSQLiteSchema(stmt);
            }

            createCaptureTables(stmt);
            runMigrations(conn);
            alignCaptureTables(conn);
        }

        logger.debug("Database schema validated/created successfully");
    }

    /**
     * Backward-compat ALTER migrations for installs predating column additions.
     * Base DDL already includes these columns for fresh installs; these are no-ops there.
     * Each statement is idempotent — duplicate-column errors are caught and logged at DEBUG.
     */
    private void runMigrations(Connection conn) {
        // v1.0.27: add trade_source column to active and archive tables
        for (String tableName : new String[]{ table(TABLE_TRADE_RECORDS), table(TABLE_TRADE_RECORDS_ARCHIVE) }) {
            String alterSql = isMySql()
                ? "ALTER TABLE " + tableName + " ADD COLUMN IF NOT EXISTS trade_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN'"
                : "ALTER TABLE " + tableName + " ADD COLUMN trade_source TEXT NOT NULL DEFAULT 'UNKNOWN'";
            try (PreparedStatement s = conn.prepareStatement(alterSql)) {
                s.execute();
                logger.debug("Migration applied: added trade_source to " + tableName);
            } catch (SQLException e) {
                logger.debug("Migration skip (already applied or table absent): " + tableName + " - " + e.getMessage());
            }
        }

        // #191: add item_type column to active and archive tables
        for (String tableName : new String[]{ table(TABLE_TRADE_RECORDS), table(TABLE_TRADE_RECORDS_ARCHIVE) }) {
            String alterSql = isMySql()
                ? "ALTER TABLE " + tableName + " ADD COLUMN IF NOT EXISTS item_type VARCHAR(64)"
                : "ALTER TABLE " + tableName + " ADD COLUMN item_type TEXT";
            try (PreparedStatement s = conn.prepareStatement(alterSql)) {
                s.execute();
                logger.debug("Migration applied: added item_type to " + tableName);
            } catch (SQLException e) {
                logger.debug("Migration skip (already applied or table absent): " + tableName + " - " + e.getMessage());
            }
        }

        // #191: index for per-item analytics on active table
        String idxSql = "CREATE INDEX IF NOT EXISTS idx_" + getTablePrefix() + "trade_records_item_type ON "
                + table(TABLE_TRADE_RECORDS) + "(item_type)";
        try (PreparedStatement s = conn.prepareStatement(idxSql)) {
            s.execute();
            logger.debug("Migration applied: item_type index on " + table(TABLE_TRADE_RECORDS));
        } catch (SQLException e) {
            logger.debug("Migration skip (index already exists): " + e.getMessage());
        }

        // Shop grouping: add group_id column to shops table
        String groupColSql = isMySql()
            ? "ALTER TABLE " + table(TABLE_SHOPS) + " ADD COLUMN IF NOT EXISTS group_id INT DEFAULT NULL"
            : "ALTER TABLE " + table(TABLE_SHOPS) + " ADD COLUMN group_id INTEGER DEFAULT NULL";
        try (PreparedStatement s = conn.prepareStatement(groupColSql)) {
            s.execute();
            logger.debug("Migration applied: added group_id to " + table(TABLE_SHOPS));
        } catch (SQLException e) {
            logger.debug("Migration skip (already applied): group_id - " + e.getMessage());
        }

        String groupIdxSql = "CREATE INDEX IF NOT EXISTS idx_" + getTablePrefix() + "shops_group ON "
                + table(TABLE_SHOPS) + "(group_id)";
        try (PreparedStatement s = conn.prepareStatement(groupIdxSql)) {
            s.execute();
            logger.debug("Migration applied: group_id index on " + table(TABLE_SHOPS));
        } catch (SQLException e) {
            logger.debug("Migration skip (index already exists): " + e.getMessage());
        }
    }

    /** Engine of every table of this plugin on MySQL. */
    static final String CAPTURE_ENGINE = "InnoDB";
    /** Used when the collation of the trade table cannot be read. */
    static final String DEFAULT_COLLATION = "utf8mb4_general_ci";

    /**
     * A capture table made by 1.1.60 or 1.1.61 has the defaults of the database, not those of the older
     * tables (fourz/Ravenkaft-Dev#2902). This gives the three capture tables the collation of the trade
     * table and the InnoDB engine. It reads information_schema first and changes a table only when it
     * differs, so a second start changes nothing. A failure is logged and does not stop the start.
     */
    private void alignCaptureTables(Connection conn) {
        if (!isMySql()) {
            return;
        }
        String[] capture = { table(TABLE_STOCK_READINGS), table(TABLE_TRADE_ATTEMPTS), table(TABLE_LISTING_HISTORY) };
        String sql = "SELECT TABLE_NAME, TABLE_COLLATION, ENGINE FROM information_schema.TABLES "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN (?, ?, ?, ?)";
        java.util.Map<String, String[]> found = new java.util.HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table(TABLE_TRADE_RECORDS));
            for (int i = 0; i < capture.length; i++) {
                ps.setString(i + 2, capture[i]);
            }
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.put(rs.getString(1).toLowerCase(java.util.Locale.ROOT),
                        new String[] { rs.getString(2), rs.getString(3) });
                }
            }
        } catch (SQLException e) {
            logger.warning("Capture tables: could not read the table collations: " + e.getMessage());
            return;
        }
        String[] reference = found.get(table(TABLE_TRADE_RECORDS).toLowerCase(java.util.Locale.ROOT));
        String collation = reference == null ? null : reference[0];
        for (String name : capture) {
            String[] now = found.get(name.toLowerCase(java.util.Locale.ROOT));
            if (now == null) {
                continue;
            }
            for (String alter : captureAlignSql(name, now[0], now[1], collation)) {
                try (Statement st = conn.createStatement()) {
                    st.execute(alter);
                    logger.info("Capture tables: " + alter);
                } catch (SQLException e) {
                    logger.warning("Capture tables: failed: " + alter + " - " + e.getMessage());
                }
            }
        }
    }

    /**
     * The statements that give one capture table the wanted collation and engine; empty when it has both.
     * A collation name that is not plain letters, digits and underscores is not used.
     */
    static java.util.List<String> captureAlignSql(String tableName, String collationNow, String engineNow,
                                                  String wantedCollation) {
        String wanted = wantedCollation != null && wantedCollation.matches("[A-Za-z0-9]+_[A-Za-z0-9_]+")
            ? wantedCollation : DEFAULT_COLLATION;
        java.util.List<String> out = new java.util.ArrayList<>();
        if (collationNow == null || !collationNow.equalsIgnoreCase(wanted)) {
            String charset = wanted.substring(0, wanted.indexOf('_'));
            out.add("ALTER TABLE " + tableName + " CONVERT TO CHARACTER SET " + charset + " COLLATE " + wanted);
        }
        if (engineNow == null || !engineNow.equalsIgnoreCase(CAPTURE_ENGINE)) {
            out.add("ALTER TABLE " + tableName + " ENGINE=" + CAPTURE_ENGINE);
        }
        return out;
    }

    /**
     * The three capture tables of #2902. CREATE TABLE IF NOT EXISTS, so a server that already has the
     * older tables gets these at its next start and a second start changes nothing (#1563).
     */
    private void createCaptureTables(Statement stmt) throws SQLException {
        boolean mysql = isMySql();
        String p = getTablePrefix();
        String id = mysql ? "BIGINT AUTO_INCREMENT PRIMARY KEY" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        String text = mysql ? "MEDIUMTEXT" : "TEXT";
        // The same ending as the nine older tables. Without it the tables took the defaults of the
        // database: utf8mb4_unicode_ci on RVNK Dev (a join to an older table failed with "Illegal mix
        // of collations"), latin1 and MyISAM on Event and production (fourz/Ravenkaft-Dev#2902).
        String end = mysql ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : "";
        String stock = table(TABLE_STOCK_READINGS);
        String attempts = table(TABLE_TRADE_ATTEMPTS);
        String history = table(TABLE_LISTING_HISTORY);

        stmt.execute("CREATE TABLE IF NOT EXISTS " + stock + " ("
                + "reading_id " + id + ", "
                + "shop_id INT NOT NULL, "
                + "item_key VARCHAR(64), "
                + "quantity INT NOT NULL, "
                + "source VARCHAR(8) NOT NULL, "
                + "read_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + (mysql ? ", INDEX idx_" + p + "stock_shop_time (shop_id, read_at), INDEX idx_" + p
                    + "stock_time (read_at)" : "")
                + ")" + end);
        stmt.execute("CREATE TABLE IF NOT EXISTS " + attempts + " ("
                + "attempt_id " + id + ", "
                + "shop_id INT NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, "
                + "item_key VARCHAR(64), "
                + "reason VARCHAR(16) NOT NULL, "
                + "attempted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + (mysql ? ", INDEX idx_" + p + "attempts_shop_time (shop_id, attempted_at), INDEX idx_" + p
                    + "attempts_time (attempted_at)" : "")
                + ")" + end);
        stmt.execute("CREATE TABLE IF NOT EXISTS " + history + " ("
                + "history_id " + id + ", "
                + "shop_id INT NOT NULL, "
                + "change_type VARCHAR(8) NOT NULL, "
                + "offer_item_before VARCHAR(64), "
                + "offer_qty_before INT, "
                + "offer_item_after VARCHAR(64), "
                + "offer_qty_after INT, "
                + "offer_before " + text + ", "
                + "offer_after " + text + ", "
                + "payments_before " + text + ", "
                + "payments_after " + text + ", "
                + "changed_by VARCHAR(36), "
                + "changed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + (mysql ? ", INDEX idx_" + p + "listing_shop_time (shop_id, changed_at)" : "")
                + ")" + end);
        if (!mysql) {
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "stock_shop_time ON " + stock + "(shop_id, read_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "stock_time ON " + stock + "(read_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "attempts_shop_time ON " + attempts
                + "(shop_id, attempted_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "attempts_time ON " + attempts + "(attempted_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "listing_shop_time ON " + history
                + "(shop_id, changed_at)");
        }
    }

    private void createMySQLSchema(Statement stmt) throws SQLException {
        String shops = table(TABLE_SHOPS);
        String tradeRecords = table(TABLE_TRADE_RECORDS);
        String tradeRecordsArchive = table(TABLE_TRADE_RECORDS_ARCHIVE);
        String shopMetadata = table(TABLE_SHOP_METADATA);
        String shopRatings = table(TABLE_SHOP_RATINGS);
        String p = getTablePrefix();

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shops + " (" +
                "shop_id INT AUTO_INCREMENT PRIMARY KEY, " +
                "owner_uuid VARCHAR(36) NOT NULL, " +
                "shop_name VARCHAR(64), " +
                "shop_type VARCHAR(16) NOT NULL DEFAULT 'BARTER', " +
                "location_world VARCHAR(64), " +
                "location_x DOUBLE, " +
                "location_y DOUBLE, " +
                "location_z DOUBLE, " +
                "chest_location_world VARCHAR(64), " +
                "chest_location_x DOUBLE, " +
                "chest_location_y DOUBLE, " +
                "chest_location_z DOUBLE, " +
                "is_active BOOLEAN NOT NULL DEFAULT TRUE, " +
                "group_id INT DEFAULT NULL, " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "last_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, " +
                "INDEX idx_" + p + "owner (owner_uuid), " +
                "INDEX idx_" + p + "location (location_world, location_x, location_y, location_z), " +
                "INDEX idx_" + p + "active (is_active), " +
                "INDEX idx_" + p + "shops_group (group_id)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + tradeRecords + " (" +
                "transaction_id VARCHAR(36) PRIMARY KEY, " +
                "shop_id INT NOT NULL, " +
                "buyer_uuid VARCHAR(36) NOT NULL, " +
                "seller_uuid VARCHAR(36) NOT NULL, " +
                "item_stack_data TEXT NOT NULL, " +
                "quantity INT NOT NULL, " +
                "currency_material VARCHAR(64), " +
                "price_paid INT NOT NULL DEFAULT 0, " +
                "status VARCHAR(16) NOT NULL DEFAULT 'COMPLETED', " +
                "trade_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN', " +
                "item_type VARCHAR(64), " +
                "completed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "INDEX idx_" + p + "buyer (buyer_uuid), " +
                "INDEX idx_" + p + "seller (seller_uuid), " +
                "INDEX idx_" + p + "shop_trade (shop_id), " +
                "INDEX idx_" + p + "status (status), " +
                "INDEX idx_" + p + "completed (completed_at), " +
                "INDEX idx_" + p + "item_type (item_type)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + tradeRecordsArchive + " (" +
                "transaction_id VARCHAR(36) PRIMARY KEY, " +
                "shop_id INT NOT NULL, " +
                "buyer_uuid VARCHAR(36) NOT NULL, " +
                "seller_uuid VARCHAR(36) NOT NULL, " +
                "item_stack_data TEXT NOT NULL, " +
                "quantity INT NOT NULL, " +
                "currency_material VARCHAR(64), " +
                "price_paid INT NOT NULL DEFAULT 0, " +
                "status VARCHAR(16) NOT NULL DEFAULT 'COMPLETED', " +
                "trade_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN', " +
                "item_type VARCHAR(64), " +
                "completed_at TIMESTAMP NOT NULL, " +
                "archived_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "INDEX idx_" + p + "archive_completed (completed_at), " +
                "INDEX idx_" + p + "archive_archived (archived_at)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopMetadata + " (" +
                "shop_id INT NOT NULL, " +
                "meta_key VARCHAR(64) NOT NULL, " +
                "meta_value TEXT, " +
                "PRIMARY KEY (shop_id, meta_key), " +
                "FOREIGN KEY (shop_id) REFERENCES " + shops + "(shop_id) ON DELETE CASCADE" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopRatings + " (" +
                "rating_id INT AUTO_INCREMENT PRIMARY KEY, " +
                "shop_id INT NOT NULL, " +
                "rater_uuid VARCHAR(36) NOT NULL, " +
                "rating INT NOT NULL, " +
                "review TEXT, " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "UNIQUE KEY uq_" + p + "shop_rater (shop_id, rater_uuid), " +
                "FOREIGN KEY (shop_id) REFERENCES " + shops + "(shop_id) ON DELETE CASCADE, " +
                "INDEX idx_" + p + "ratings_shop (shop_id)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        String dailySummary = table(TABLE_TRADE_DAILY_SUMMARY);
        String monthlySummary = table(TABLE_TRADE_MONTHLY_SUMMARY);

        stmt.execute("CREATE TABLE IF NOT EXISTS " + dailySummary + " (" +
                "summary_id INT AUTO_INCREMENT PRIMARY KEY, " +
                "shop_id INT NOT NULL, " +
                "summary_date DATE NOT NULL, " +
                "trade_count INT NOT NULL DEFAULT 0, " +
                "total_qty INT NOT NULL DEFAULT 0, " +
                "unique_buyers INT NOT NULL DEFAULT 0, " +
                "UNIQUE KEY uq_" + p + "daily_shop_date (shop_id, summary_date), " +
                "INDEX idx_" + p + "daily_date (summary_date), " +
                "INDEX idx_" + p + "daily_shop (shop_id)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + monthlySummary + " (" +
                "summary_id INT AUTO_INCREMENT PRIMARY KEY, " +
                "shop_id INT NOT NULL, " +
                "summary_month DATE NOT NULL, " +
                "trade_count INT NOT NULL DEFAULT 0, " +
                "total_qty INT NOT NULL DEFAULT 0, " +
                "unique_buyers INT NOT NULL DEFAULT 0, " +
                "UNIQUE KEY uq_" + p + "monthly_shop_month (shop_id, summary_month), " +
                "INDEX idx_" + p + "monthly_month (summary_month), " +
                "INDEX idx_" + p + "monthly_shop (shop_id)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        String shopGroups = table(TABLE_SHOP_GROUPS);
        String shopGroupMembers = table(TABLE_SHOP_GROUP_MEMBERS);

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopGroups + " (" +
                "group_id INT AUTO_INCREMENT PRIMARY KEY, " +
                "group_name VARCHAR(64) NOT NULL, " +
                "owner_uuid VARCHAR(36) NOT NULL, " +
                "world VARCHAR(64) NOT NULL, " +
                "is_active TINYINT(1) NOT NULL DEFAULT 1, " +
                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "last_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, " +
                "INDEX idx_" + p + "groups_owner (owner_uuid), " +
                "INDEX idx_" + p + "groups_world (world), " +
                "INDEX idx_" + p + "groups_owner_active (owner_uuid, is_active)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopGroupMembers + " (" +
                "group_id INT NOT NULL, " +
                "member_uuid VARCHAR(36) NOT NULL, " +
                "role VARCHAR(16) NOT NULL DEFAULT 'CO_OWNER', " +
                "added_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "PRIMARY KEY (group_id, member_uuid), " +
                "INDEX idx_" + p + "group_members_member (member_uuid), " +
                "FOREIGN KEY (group_id) REFERENCES " + shopGroups + "(group_id) ON DELETE CASCADE" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    private void createSQLiteSchema(Statement stmt) throws SQLException {
        String shops = table(TABLE_SHOPS);
        String tradeRecords = table(TABLE_TRADE_RECORDS);
        String tradeRecordsArchive = table(TABLE_TRADE_RECORDS_ARCHIVE);
        String shopMetadata = table(TABLE_SHOP_METADATA);
        String shopRatings = table(TABLE_SHOP_RATINGS);
        String p = getTablePrefix();

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shops + " (" +
                "shop_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "owner_uuid TEXT NOT NULL, " +
                "shop_name TEXT, " +
                "shop_type TEXT NOT NULL DEFAULT 'BARTER', " +
                "location_world TEXT, " +
                "location_x REAL, " +
                "location_y REAL, " +
                "location_z REAL, " +
                "chest_location_world TEXT, " +
                "chest_location_x REAL, " +
                "chest_location_y REAL, " +
                "chest_location_z REAL, " +
                "is_active INTEGER NOT NULL DEFAULT 1, " +
                "group_id INTEGER DEFAULT NULL, " +
                "created_at TEXT DEFAULT CURRENT_TIMESTAMP, " +
                "last_modified TEXT DEFAULT CURRENT_TIMESTAMP" +
                ")");

        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "shops_owner ON " + shops + "(owner_uuid)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "shops_location ON " + shops + "(location_world, location_x, location_y, location_z)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "shops_active ON " + shops + "(is_active)");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + tradeRecords + " (" +
                "transaction_id TEXT PRIMARY KEY, " +
                "shop_id INTEGER NOT NULL, " +
                "buyer_uuid TEXT NOT NULL, " +
                "seller_uuid TEXT NOT NULL, " +
                "item_stack_data TEXT NOT NULL, " +
                "quantity INTEGER NOT NULL, " +
                "currency_material TEXT, " +
                "price_paid INTEGER NOT NULL DEFAULT 0, " +
                "status TEXT NOT NULL DEFAULT 'COMPLETED', " +
                "trade_source TEXT NOT NULL DEFAULT 'UNKNOWN', " +
                "item_type TEXT, " +
                "completed_at TEXT DEFAULT CURRENT_TIMESTAMP, " +
                "FOREIGN KEY (shop_id) REFERENCES " + shops + "(shop_id) ON DELETE CASCADE" +
                ")");

        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_buyer ON " + tradeRecords + "(buyer_uuid)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_seller ON " + tradeRecords + "(seller_uuid)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_shop ON " + tradeRecords + "(shop_id)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_item_type ON " + tradeRecords + "(item_type)");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + tradeRecordsArchive + " (" +
                "transaction_id TEXT PRIMARY KEY, " +
                "shop_id INTEGER NOT NULL, " +
                "buyer_uuid TEXT NOT NULL, " +
                "seller_uuid TEXT NOT NULL, " +
                "item_stack_data TEXT NOT NULL, " +
                "quantity INTEGER NOT NULL, " +
                "currency_material TEXT, " +
                "price_paid INTEGER NOT NULL DEFAULT 0, " +
                "status TEXT NOT NULL DEFAULT 'COMPLETED', " +
                "trade_source TEXT NOT NULL DEFAULT 'UNKNOWN', " +
                "item_type TEXT, " +
                "completed_at TEXT NOT NULL, " +
                "archived_at TEXT DEFAULT CURRENT_TIMESTAMP" +
                ")");

        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_archive_completed ON " + tradeRecordsArchive + "(completed_at)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "trade_records_archive_archived ON " + tradeRecordsArchive + "(archived_at)");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopMetadata + " (" +
                "shop_id INTEGER NOT NULL, " +
                "meta_key TEXT NOT NULL, " +
                "meta_value TEXT, " +
                "PRIMARY KEY (shop_id, meta_key), " +
                "FOREIGN KEY (shop_id) REFERENCES " + shops + "(shop_id) ON DELETE CASCADE" +
                ")");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopRatings + " (" +
                "rating_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "shop_id INTEGER NOT NULL, " +
                "rater_uuid TEXT NOT NULL, " +
                "rating INTEGER NOT NULL CHECK (rating >= 1 AND rating <= 5), " +
                "review TEXT, " +
                "created_at TEXT DEFAULT CURRENT_TIMESTAMP, " +
                "UNIQUE(shop_id, rater_uuid), " +
                "FOREIGN KEY (shop_id) REFERENCES " + shops + "(shop_id) ON DELETE CASCADE" +
                ")");

        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "shop_ratings_shop_id ON " + shopRatings + "(shop_id)");

        String dailySummary = table(TABLE_TRADE_DAILY_SUMMARY);
        String monthlySummary = table(TABLE_TRADE_MONTHLY_SUMMARY);

        stmt.execute("CREATE TABLE IF NOT EXISTS " + dailySummary + " (" +
                "summary_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "shop_id INTEGER NOT NULL, " +
                "summary_date TEXT NOT NULL, " +
                "trade_count INTEGER NOT NULL DEFAULT 0, " +
                "total_qty INTEGER NOT NULL DEFAULT 0, " +
                "unique_buyers INTEGER NOT NULL DEFAULT 0, " +
                "UNIQUE(shop_id, summary_date)" +
                ")");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "daily_date ON " + dailySummary + "(summary_date)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "daily_shop ON " + dailySummary + "(shop_id)");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + monthlySummary + " (" +
                "summary_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "shop_id INTEGER NOT NULL, " +
                "summary_month TEXT NOT NULL, " +
                "trade_count INTEGER NOT NULL DEFAULT 0, " +
                "total_qty INTEGER NOT NULL DEFAULT 0, " +
                "unique_buyers INTEGER NOT NULL DEFAULT 0, " +
                "UNIQUE(shop_id, summary_month)" +
                ")");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "monthly_month ON " + monthlySummary + "(summary_month)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "monthly_shop ON " + monthlySummary + "(shop_id)");

        String shopGroups = table(TABLE_SHOP_GROUPS);
        String shopGroupMembers = table(TABLE_SHOP_GROUP_MEMBERS);

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopGroups + " (" +
                "group_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "group_name TEXT NOT NULL, " +
                "owner_uuid TEXT NOT NULL, " +
                "world TEXT NOT NULL, " +
                "is_active INTEGER NOT NULL DEFAULT 1, " +
                "created_at TEXT DEFAULT (datetime('now')), " +
                "last_modified TEXT DEFAULT (datetime('now'))" +
                ")");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "groups_owner ON " + shopGroups + "(owner_uuid)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "groups_world ON " + shopGroups + "(world)");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "groups_owner_active ON " + shopGroups + "(owner_uuid, is_active)");

        stmt.execute("CREATE TABLE IF NOT EXISTS " + shopGroupMembers + " (" +
                "group_id INTEGER NOT NULL, " +
                "member_uuid TEXT NOT NULL, " +
                "role TEXT NOT NULL DEFAULT 'CO_OWNER', " +
                "added_at TEXT DEFAULT (datetime('now')), " +
                "PRIMARY KEY (group_id, member_uuid), " +
                "FOREIGN KEY (group_id) REFERENCES " + shopGroups + "(group_id) ON DELETE CASCADE" +
                ")");
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_" + p + "group_members_member ON " + shopGroupMembers + "(member_uuid)");
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (delegate == null) {
            throw new SQLException("Connection pool is not initialized");
        }
        return delegate.getConnection();
    }

    @Override
    public CompletableFuture<Connection> getConnectionAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return getConnection();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to get database connection", e);
            }
        });
    }

    @Override
    public void shutdown() {
        if (delegate != null) {
            logger.info("Shutting down database layer...");
            delegate.shutdown();
            delegate = null;
            logger.info("Database layer shut down");
        }
    }

    @Override
    public void reload() throws SQLException {
        logger.info("Reloading database layer (" + databaseType + ")...");
        shutdown();
        initialize();
        logger.info("Database layer reloaded");
    }

    @Override
    public boolean isHealthy() {
        if (delegate == null) return false;
        try (Connection conn = delegate.getConnection()) {
            return conn.isValid(5);
        } catch (SQLException e) {
            logger.warning("Database health check failed: " + e.getMessage());
            return false;
        }
    }

    @Override
    public int getActiveConnections() {
        // Pool metrics not exposed through RVNKCore's ConnectionProvider interface
        return 0;
    }

    @Override
    public int getIdleConnections() {
        return 0;
    }

    @Override
    public int getMaxPoolSize() {
        return 0;
    }

    /**
     * Dialect of the pool actually in use. In shared mode that is RVNKCore's pool, which serves
     * SQLite when RVNKCore falls back - while this plugin's own config still says mysql. Choosing
     * the schema from the config sent MySQL DDL to SQLite and dropped BarterShops to in-memory
     * storage (#2103).
     */
    private boolean isMySql() {
        String type = getDatabaseType();
        return org.fourz.BarterShops.data.Dialects.isMySql(type);
    }

    @Override
    public String getDatabaseType() {
        return delegate != null ? delegate.getDatabaseType() : databaseType;
    }

    @Override
    public boolean validateSchema() {
        try (Connection conn = getConnection()) {
            var meta = conn.getMetaData();
            var rs = meta.getTables(null, null, table(TABLE_SHOPS), null);
            return rs.next();
        } catch (SQLException e) {
            logger.warning("Schema validation failed: " + e.getMessage());
            return false;
        }
    }

    @Override
    public boolean runMigrations() {
        try {
            createSchema();
            return true;
        } catch (SQLException e) {
            logger.error("Failed to run database migrations: " + e.getMessage());
            return false;
        }
    }

    @Override
    public String getTablePrefix() {
        return tablePrefix != null ? tablePrefix : "";
    }

    @Override
    public String table(String baseName) {
        if (tablePrefix == null || tablePrefix.isEmpty()) {
            return baseName;
        }
        return tablePrefix + baseName;
    }
}
