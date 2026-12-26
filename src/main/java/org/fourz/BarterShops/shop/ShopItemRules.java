package org.fourz.BarterShops.shop;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Which items a shop treats as single, unique pieces (#2845, Derek 2026-12-26).
 *
 * <p>An item is "non-stacking" for a shop when its max stack size is 1, or when it carries a custom
 * model (custom_model_data or item_model), a custom name, or lore. So a hat (a carved pumpkin with a
 * model, a name and lore) is sold one at a time and keeps its metadata, even though the item type
 * itself stacks. The item is not changed; only the shop's choice of mode and chest rule uses this.
 * Slot-space math (how many fit in a slot) keeps using {@link ItemStack#getMaxStackSize()}.
 */
public final class ShopItemRules {

    private ShopItemRules() {
    }

    /** True when a shop should treat this item as a single, unique piece. */
    public static boolean isShopUnique(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return false;
        if (item.getMaxStackSize() <= 1) return true;
        // A plain ItemStack needs the server's item factory for hasItemMeta(). A live server always
        // has one; unit tests that build real ItemStacks without a server do not, and their items
        // carry no meta anyway.
        boolean noServer = item.getClass() == ItemStack.class && org.bukkit.Bukkit.getItemFactory() == null;
        if (noServer || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return false;
        return meta.hasCustomModelData()
                || meta.hasCustomModelDataComponent()
                || meta.hasItemModel()
                || meta.hasDisplayName()
                || meta.hasLore();
    }

    /** True when a shop may trade this item in bulk (the opposite of {@link #isShopUnique}). */
    public static boolean isShopStackable(ItemStack item) {
        return item != null && item.getType() != Material.AIR && !isShopUnique(item);
    }
}
