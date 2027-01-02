package org.fourz.BarterShops.capture;

import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The key under which an item is counted in the economy data (fourz/Ravenkaft-Dev#2902).
 *
 * <p>A plain item is its material name: {@code DIAMOND}. An item with meta (a name, enchantments, a
 * written book) is the material, {@code #} and eight hex characters of a hash of its meta:
 * {@code DIAMOND_SWORD#3fa91c07}. So a named or enchanted item is not counted as the plain one, and two
 * items with the same meta get the same key. The key fits the {@code item_type} column (64 characters).</p>
 */
public final class ItemKeys {

    private ItemKeys() {}

    /** @return the key, or null for no item */
    public static String of(ItemStack item) {
        if (item == null) return null;
        String meta = null;
        if (item.hasItemMeta()) {
            ItemMeta m = item.getItemMeta();
            if (m != null) {
                try {
                    meta = m.getAsString();
                } catch (Throwable t) {
                    meta = String.valueOf(m);
                }
            }
        }
        return of(item.getType().name(), meta);
    }

    /** @param meta the item's meta as text; null, empty or "{}" for a plain item */
    public static String of(String material, String meta) {
        if (material == null) return null;
        if (meta == null || meta.isBlank() || "{}".equals(meta.trim())) return material;
        return material + "#" + hash8(meta);
    }

    /** The material of a key: the part before {@code #}. */
    public static String material(String key) {
        if (key == null) return null;
        int at = key.indexOf('#');
        return at < 0 ? key : key.substring(0, at);
    }

    /**
     * The key for an old trade row, from its {@code item_stack_data} text ({@code MATERIAL:qty}). The old
     * rows kept no meta, so the key is the material only.
     */
    public static String fromStackData(String itemStackData) {
        if (itemStackData == null || itemStackData.isBlank()) return "UNKNOWN";
        int colon = itemStackData.indexOf(':');
        String material = (colon > 0 ? itemStackData.substring(0, colon) : itemStackData).trim();
        return material.isEmpty() ? "UNKNOWN" : material;
    }

    private static String hash8(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                out.append(String.format("%02x", d[i]));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            return String.format("%08x", text.hashCode());
        }
    }
}
