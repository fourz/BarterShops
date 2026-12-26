package org.fourz.BarterShops.shop;

/**
 * How a non-stacking shop sells (#2845).
 * <ul>
 *   <li>{@link #EXACT}: only exact copies of the configured item (name, enchantments, damage,
 *       contents); the chest accepts only those copies.</li>
 *   <li>{@link #BIN}: any non-stacking item in the chest at one price; the customer picks the item
 *       from a menu. A non-stacking shop saved before the modes existed is a bin, as the original
 *       spec defines it.</li>
 * </ul>
 */
public enum NonStackMode {
    EXACT,
    BIN;

    /** Parses a stored value; null or unknown gives null (the caller treats null as BIN). */
    public static NonStackMode parse(String value) {
        if (value == null) return null;
        try {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
