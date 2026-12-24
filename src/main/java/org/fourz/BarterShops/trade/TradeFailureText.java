package org.fourz.BarterShops.trade;

import java.util.Locale;

/**
 * Short sign text and a chat line for a failed trade (#2822). The sign has room for two short lines
 * (about 15 characters each); the engine's message, e.g. "Trade failed and rolled back: Shop inventory
 * full - cannot accept payment", went onto one sign line and was cut off, and no chat line was sent.
 */
public final class TradeFailureText {

    private TradeFailureText() {}

    /** Why a trade failed, as far as the customer and the owner need to know. */
    public enum Reason { SHOP_FULL, OUT_OF_STOCK, NO_PAYMENT, BUYER_FULL, OWN_SHOP, OTHER }

    public static Reason reason(String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (m.contains("shop inventory full")) return Reason.SHOP_FULL;
        if (m.contains("out of stock")) return Reason.OUT_OF_STOCK;
        if (m.contains("insufficient payment") || m.contains("failed to take payment")) return Reason.NO_PAYMENT;
        if (m.contains("inventory full") || m.contains("no room") || m.contains("not enough space")) return Reason.BUYER_FULL;
        if (m.contains("own shop")) return Reason.OWN_SHOP;
        return Reason.OTHER;
    }

    /** Two short sign lines, without colour codes. */
    public static String[] signLines(String message) {
        return switch (reason(message)) {
            case SHOP_FULL -> new String[] {"Shop is", "full"};
            case OUT_OF_STOCK -> new String[] {"Out of", "stock"};
            case NO_PAYMENT -> new String[] {"Payment", "missing"};
            case BUYER_FULL -> new String[] {"Your inventory", "is full"};
            case OWN_SHOP -> new String[] {"Your own", "shop"};
            case OTHER -> new String[] {"Trade", "failed"};
        };
    }

    /** The full reason for the customer's chat, without the engine's "Trade failed and rolled back:" prefix. */
    public static String chatLine(String message) {
        return chatLine(message, false);
    }

    /**
     * As {@link #chatLine(String)}; {@code weBuy} for a "We Buy" shop, where the chest takes the item the
     * customer sells, not a payment (#22 review).
     */
    public static String chatLine(String message, boolean weBuy) {
        if (weBuy && reason(message) == Reason.SHOP_FULL) {
            return "Trade failed: this shop's chest is full, so it cannot take the item you are selling. Nothing was taken.";
        }
        String detail = message == null ? "" : message.replaceFirst("(?i)^trade failed( and rolled back)?:\\s*", "").trim();
        return switch (reason(message)) {
            case SHOP_FULL -> "Trade failed: this shop's chest is full, so it cannot take your payment. Nothing was taken.";
            case OUT_OF_STOCK -> "Trade failed: this shop is out of stock. Nothing was taken.";
            case NO_PAYMENT -> "Trade failed: you do not have the payment. Nothing was taken.";
            case BUYER_FULL -> "Trade failed: your inventory is full. Nothing was taken.";
            case OWN_SHOP -> "You cannot trade with your own shop.";
            case OTHER -> "Trade failed" + (detail.isEmpty() ? "." : ": " + detail);
        };
    }
}
