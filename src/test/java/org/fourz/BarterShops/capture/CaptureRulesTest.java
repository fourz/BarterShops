package org.fourz.BarterShops.capture;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The decisions of the economy data capture (fourz/Ravenkaft-Dev#2902). */
class CaptureRulesTest {

    private static final long MIN = 60_000L;

    @Test
    void threeClicksInsideTheWindowCountOnceAndAClickAfterItCountsAgain() {
        CaptureRules.AttemptWindow window = new CaptureRules.AttemptWindow(10 * MIN);
        UUID player = UUID.randomUUID();
        long t0 = 1_000_000L;
        assertTrue(window.first(7, player, "OUT_OF_STOCK", t0));
        assertFalse(window.first(7, player, "OUT_OF_STOCK", t0 + MIN));
        assertFalse(window.first(7, player, "OUT_OF_STOCK", t0 + 9 * MIN));
        assertTrue(window.first(7, player, "OUT_OF_STOCK", t0 + 10 * MIN));
    }

    @Test
    void anotherPlayerShopOrReasonHasItsOwnWindow() {
        CaptureRules.AttemptWindow window = new CaptureRules.AttemptWindow(10 * MIN);
        UUID player = UUID.randomUUID();
        assertTrue(window.first(7, player, "OUT_OF_STOCK", 1));
        assertTrue(window.first(7, UUID.randomUUID(), "OUT_OF_STOCK", 2));
        assertTrue(window.first(8, player, "OUT_OF_STOCK", 3));
        assertTrue(window.first(7, player, "NO_PAYMENT", 4));
    }

    @Test
    void sweepDropsClosedWindowsOnly() {
        CaptureRules.AttemptWindow window = new CaptureRules.AttemptWindow(10 * MIN);
        window.first(1, UUID.randomUUID(), "OUT_OF_STOCK", 0);
        window.first(2, UUID.randomUUID(), "OUT_OF_STOCK", 9 * MIN);
        window.sweep(11 * MIN);
        assertEquals(1, window.size());
    }

    @Test
    void aQuietShopGetsOneTimerReadingADay() {
        long t0 = 5 * CaptureRules.DAY_MS;
        assertTrue(CaptureRules.storeTimerReading(null, 0, 0, "DIAMOND", 12, t0), "no reading yet");
        assertFalse(CaptureRules.storeTimerReading("DIAMOND", 12, t0, "DIAMOND", 12, t0 + 15 * MIN));
        assertTrue(CaptureRules.storeTimerReading("DIAMOND", 12, t0, "DIAMOND", 11, t0 + 15 * MIN), "quantity changed");
        assertTrue(CaptureRules.storeTimerReading("DIAMOND", 12, t0, "EMERALD", 12, t0 + 15 * MIN), "item changed");
        assertTrue(CaptureRules.storeTimerReading("DIAMOND", 12, t0, "DIAMOND", 12, t0 + CaptureRules.DAY_MS));
    }

    @Test
    void aSaveWithNoChangeToOfferOrPaymentsIsNotAListingChange() {
        Map<String, String> before = new HashMap<>();
        before.put("shop_config_offering", "{\"type\":\"DIAMOND\"}");
        before.put("shop_config_price_item", "{\"type\":\"EMERALD\"}");
        before.put("shop_config_price_amount", "4");
        before.put("shop_config_is_stackable", "true");
        Map<String, String> after = new HashMap<>(before);
        after.put("shop_config_is_stackable", "false");
        after.put("ownerName", "someone");
        assertFalse(CaptureRules.listingChanged(before, after));

        after.put("shop_config_price_amount", "5");
        assertTrue(CaptureRules.listingChanged(before, after));
        after.put("shop_config_price_amount", "4");
        after.remove("shop_config_offering");
        assertTrue(CaptureRules.listingChanged(before, after));
        assertTrue(CaptureRules.listingChanged(null, before));
    }

    @Test
    void paymentsAreOneJsonTextFromTheStoredValues() {
        Map<String, String> m = new HashMap<>();
        assertNull(CaptureRules.paymentsJson(m));
        m.put("shop_config_price_item", "{\"type\":\"EMERALD\"}");
        m.put("shop_config_price_amount", "4");
        assertEquals("{\"price_item\":{\"type\":\"EMERALD\"},\"price_amount\":4,\"accepted_payments\":null}",
            CaptureRules.paymentsJson(m));
        m.put("shop_config_accepted_payments", "[{\"type\":\"EMERALD\"}]");
        m.put("shop_config_price_amount", "four");
        assertEquals("{\"price_item\":{\"type\":\"EMERALD\"},\"price_amount\":null,"
            + "\"accepted_payments\":[{\"type\":\"EMERALD\"}]}", CaptureRules.paymentsJson(m));
    }

    @Test
    void anItemWithMetaIsNotCountedAsThePlainOne() {
        assertEquals("DIAMOND", ItemKeys.of("DIAMOND", null));
        assertEquals("DIAMOND", ItemKeys.of("DIAMOND", "{}"));
        String named = ItemKeys.of("DIAMOND_SWORD", "{display-name=Sting}");
        assertTrue(named.matches("DIAMOND_SWORD#[0-9a-f]{8}"), named);
        assertEquals(named, ItemKeys.of("DIAMOND_SWORD", "{display-name=Sting}"), "stable");
        assertFalse(named.equals(ItemKeys.of("DIAMOND_SWORD", "{display-name=Glamdring}")));
        assertEquals("DIAMOND_SWORD", ItemKeys.material(named));
        assertTrue(ItemKeys.of("LIGHT_BLUE_GLAZED_TERRACOTTA_x_VERY_LONG_NAME_PAD", "{a}").length() <= 64);
    }

    @Test
    void anOldTradeRowGivesItsMaterial() {
        assertEquals("DIAMOND", ItemKeys.fromStackData("DIAMOND:3"));
        assertEquals("DIAMOND", ItemKeys.fromStackData("DIAMOND"));
        assertEquals("UNKNOWN", ItemKeys.fromStackData(null));
        assertEquals("UNKNOWN", ItemKeys.fromStackData(""));
    }
}
