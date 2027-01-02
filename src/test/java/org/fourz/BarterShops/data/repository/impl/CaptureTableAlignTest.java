package org.fourz.BarterShops.data.repository.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capture tables made by 1.1.60 and 1.1.61 took the defaults of the database (fourz/Ravenkaft-Dev#2902):
 * utf8mb4_unicode_ci on RVNK Dev, latin1_swedish_ci with MyISAM on Event and production.
 */
@DisplayName("Capture tables: collation and engine of the older tables (#2902)")
class CaptureTableAlignTest {

    private static final String T = "barter_trade_attempts";

    @Test
    @DisplayName("a table that has both is not changed")
    void nothingForAnAlignedTable() {
        assertTrue(ConnectionProviderImpl.captureAlignSql(T, "utf8mb4_general_ci", "InnoDB", "utf8mb4_general_ci").isEmpty());
        assertTrue(ConnectionProviderImpl.captureAlignSql(T, "UTF8MB4_GENERAL_CI", "innodb", "utf8mb4_general_ci").isEmpty());
    }

    @Test
    @DisplayName("RVNK Dev: unicode_ci becomes the collation of the trade table")
    void devCase() {
        assertEquals(
            List.of("ALTER TABLE " + T + " CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci"),
            ConnectionProviderImpl.captureAlignSql(T, "utf8mb4_unicode_ci", "InnoDB", "utf8mb4_general_ci"));
    }

    @Test
    @DisplayName("Event and production: latin1 MyISAM gets the collation, then the engine")
    void eventCase() {
        assertEquals(
            List.of("ALTER TABLE " + T + " CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci",
                "ALTER TABLE " + T + " ENGINE=InnoDB"),
            ConnectionProviderImpl.captureAlignSql(T, "latin1_swedish_ci", "MyISAM", "utf8mb4_general_ci"));
    }

    @Test
    @DisplayName("the wanted collation is that of the trade table; unknown or odd text falls back")
    void wantedCollation() {
        assertEquals(
            List.of("ALTER TABLE " + T + " CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"),
            ConnectionProviderImpl.captureAlignSql(T, "utf8mb4_general_ci", "InnoDB", "utf8mb4_0900_ai_ci"));
        assertTrue(ConnectionProviderImpl.captureAlignSql(T, "utf8mb4_general_ci", "InnoDB", null).isEmpty());
        assertTrue(ConnectionProviderImpl.captureAlignSql(T, "utf8mb4_general_ci", "InnoDB", "x; DROP TABLE y").isEmpty());
    }
}
