package org.fourz.BarterShops.capture;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The two "do we store this?" decisions of the economy data capture (fourz/Ravenkaft-Dev#2902), without
 * a server or a database, so a test can run them.
 */
public final class CaptureRules {

    private CaptureRules() {}

    static final long DAY_MS = 24L * 60 * 60 * 1000;

    /**
     * A timer reading is stored unless the last reading of the shop has the same item and quantity and
     * is younger than a day. So a quiet shop gets one row a day, not one every 15 minutes.
     *
     * @param lastItemKey null when the shop has no reading
     */
    public static boolean storeTimerReading(String lastItemKey, int lastQuantity, long lastAtMs,
                                            String itemKey, int quantity, long nowMs) {
        if (lastAtMs <= 0) return true;
        if (!Objects.equals(lastItemKey, itemKey) || lastQuantity != quantity) return true;
        return nowMs - lastAtMs >= DAY_MS;
    }

    /**
     * One failed attempt per player, shop and reason inside a window: 50 clicks on an empty shop count
     * once. Held in memory; a restart opens every window again, which can add one row per player and shop.
     */
    public static final class AttemptWindow {
        private final long windowMs;
        private final Map<String, Long> last = new ConcurrentHashMap<>();

        public AttemptWindow(long windowMs) {
            this.windowMs = Math.max(0, windowMs);
        }

        /** @return true when this attempt is the first in its window and must be stored */
        public boolean first(int shopId, UUID player, String reason, long nowMs) {
            String key = shopId + "|" + player + "|" + reason;
            boolean[] first = {false};
            last.compute(key, (k, at) -> {
                if (at == null || nowMs - at >= windowMs) {
                    first[0] = true;
                    return nowMs;
                }
                return at;
            });
            return first[0];
        }

        /** Drops windows that closed; called by the timer so the map does not grow for ever. */
        public void sweep(long nowMs) {
            last.values().removeIf(at -> nowMs - at >= windowMs);
        }

        int size() {
            return last.size();
        }
    }

    /**
     * The payment side of a listing as one JSON text, from the three stored metadata values. Each value
     * is already JSON (or a number) as BarterShops stores it; an absent one becomes null.
     */
    public static String paymentsJson(Map<String, String> metadata) {
        if (metadata == null) return null;
        String item = metadata.get("shop_config_price_item");
        String amount = metadata.get("shop_config_price_amount");
        String accepted = metadata.get("shop_config_accepted_payments");
        if (item == null && amount == null && accepted == null) return null;
        return "{\"price_item\":" + (item == null ? "null" : item)
            + ",\"price_amount\":" + (isNumber(amount) ? amount : "null")
            + ",\"accepted_payments\":" + (accepted == null ? "null" : accepted) + "}";
    }

    /** True when the offer or the payments differ between two metadata maps. */
    public static boolean listingChanged(Map<String, String> before, Map<String, String> after) {
        for (String key : new String[] {"shop_config_offering", "shop_config_price_item",
                "shop_config_price_amount", "shop_config_accepted_payments"}) {
            if (!Objects.equals(before == null ? null : before.get(key), after == null ? null : after.get(key))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNumber(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) return false;
        }
        return true;
    }
}
