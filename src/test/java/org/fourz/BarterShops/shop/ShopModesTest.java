package org.fourz.BarterShops.shop;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.fourz.BarterShops.container.validation.ExactItemRule;
import org.fourz.BarterShops.container.validation.UnstackableItemOnlyRule;
import org.fourz.BarterShops.sign.BarterSign;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** #2845: which items shops treat as single pieces, the stored mode, and the exact-copy chest rule. */
class ShopModesTest {

    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void server() {
        // A live server has an item factory; ShopItemRules only reads meta when there is one.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(ItemFactory.class));
    }

    @AfterEach
    void close() {
        bukkit.close();
    }

    private static ItemStack item(Material type, int maxStack, ItemMeta meta) {
        ItemStack it = mock(ItemStack.class);
        when(it.getType()).thenReturn(type);
        when(it.getMaxStackSize()).thenReturn(maxStack);
        when(it.hasItemMeta()).thenReturn(meta != null);
        when(it.getItemMeta()).thenReturn(meta);
        return it;
    }

    private static ItemMeta meta(boolean cmd, boolean cmdComponent, boolean model, boolean name, boolean lore) {
        ItemMeta m = mock(ItemMeta.class);
        when(m.hasCustomModelData()).thenReturn(cmd);
        when(m.hasCustomModelDataComponent()).thenReturn(cmdComponent);
        when(m.hasItemModel()).thenReturn(model);
        when(m.hasDisplayName()).thenReturn(name);
        when(m.hasLore()).thenReturn(lore);
        return m;
    }

    @Test
    @DisplayName("max stack 1 is a single piece (sword, tool)")
    void maxStackOne() {
        assertTrue(ShopItemRules.isShopUnique(item(Material.DIAMOND_SWORD, 1, null)));
    }

    @Test
    @DisplayName("a plain stacking item stays stackable (logs)")
    void plainStacks() {
        assertFalse(ShopItemRules.isShopUnique(item(Material.OAK_LOG, 64, null)));
        assertFalse(ShopItemRules.isShopUnique(item(Material.OAK_LOG, 64, meta(false, false, false, false, false))));
        assertTrue(ShopItemRules.isShopStackable(item(Material.OAK_LOG, 64, null)));
    }

    @Test
    @DisplayName("a hat (stacking type with model, name or lore) is a single piece")
    void hatIsUnique() {
        assertTrue(ShopItemRules.isShopUnique(item(Material.CARVED_PUMPKIN, 64, meta(true, false, false, false, false))));
        assertTrue(ShopItemRules.isShopUnique(item(Material.CARVED_PUMPKIN, 64, meta(false, true, false, false, false))));
        assertTrue(ShopItemRules.isShopUnique(item(Material.CARVED_PUMPKIN, 64, meta(false, false, true, false, false))));
        assertTrue(ShopItemRules.isShopUnique(item(Material.DIAMOND, 64, meta(false, false, false, true, false))));
        assertTrue(ShopItemRules.isShopUnique(item(Material.DIAMOND, 64, meta(false, false, false, false, true))));
    }

    @Test
    @DisplayName("null and air are neither")
    void nullAndAir() {
        assertFalse(ShopItemRules.isShopUnique(null));
        assertFalse(ShopItemRules.isShopStackable(null));
        assertFalse(ShopItemRules.isShopUnique(item(Material.AIR, 64, null)));
    }

    @Test
    @DisplayName("the bin chest rule follows the same rule: a renamed stack is accepted, plain logs are not")
    void binRule() {
        UnstackableItemOnlyRule rule = new UnstackableItemOnlyRule();
        assertTrue(rule.validate(item(Material.DIAMOND, 64, meta(false, false, false, true, false))).isValid());
        assertFalse(rule.validate(item(Material.OAK_LOG, 64, null)).isValid());
        assertTrue(rule.validate(item(Material.DIAMOND_SWORD, 1, null)).isValid());
    }

    @Test
    @DisplayName("the exact chest rule accepts only isSimilar copies")
    void exactRule() {
        ItemStack template = mock(ItemStack.class);
        ItemStack copy = item(Material.DIAMOND_SWORD, 1, null);
        ItemStack lookAlike = item(Material.DIAMOND_SWORD, 1, null);
        when(template.clone()).thenReturn(template);
        when(template.isSimilar(copy)).thenReturn(true);
        when(template.isSimilar(lookAlike)).thenReturn(false);
        ExactItemRule rule = new ExactItemRule(template);
        assertTrue(rule.validate(copy).isValid());
        assertFalse(rule.validate(lookAlike).isValid());
        assertTrue(rule.validate(null).isValid());
    }

    @Test
    @DisplayName("stored mode: EXACT and BIN parse; missing or unknown is null (treated as BIN)")
    void parseMode() {
        assertEquals(NonStackMode.EXACT, NonStackMode.parse("EXACT"));
        assertEquals(NonStackMode.BIN, NonStackMode.parse(" bin "));
        assertNull(NonStackMode.parse(null));
        assertNull(NonStackMode.parse("nonsense"));
    }

    private static BarterSign sign(ItemStack offering, boolean stackable, NonStackMode mode) {
        BarterSign b = new BarterSign.Builder().id("t").owner(java.util.UUID.randomUUID()).build();
        if (offering != null) b.configureStackableShop(offering, 1);
        b.setStackable(stackable);
        b.setNonStackMode(mode);
        return b;
    }

    @Test
    @DisplayName("a non-stacking shop is EXACT only when chosen and an offer is set; otherwise BIN")
    void exactOrBin() {
        ItemStack sword = item(Material.DIAMOND_SWORD, 1, null);
        when(sword.clone()).thenReturn(sword);
        assertTrue(sign(sword, false, NonStackMode.EXACT).isExactShop());
        assertTrue(sign(sword, false, NonStackMode.BIN).isBinShop());
        // saved before the modes existed: no stored mode -> bin (the original spec)
        assertTrue(sign(sword, false, null).isBinShop());
        // EXACT without an offer cannot sell anything exact -> bin
        assertTrue(sign(null, false, NonStackMode.EXACT).isBinShop());
        // a stackable shop is neither
        BarterSign logs = sign(null, true, NonStackMode.EXACT);
        assertFalse(logs.isExactShop());
        assertFalse(logs.isBinShop());
    }

    @Test
    @DisplayName("[Shop Type] screen names the mode: STACK, EXACT or BIN, never UNIQ")
    void typeScreenLabel() {
        ItemStack sword = item(Material.DIAMOND_SWORD, 1, null);
        when(sword.clone()).thenReturn(sword);
        java.util.function.Function<BarterSign, String> line3 = b -> {
            b.setTypeDetected(true);
            return org.fourz.BarterShops.sign.factory.SignLayoutFactory.createTypeLayout(b)[3];
        };
        BarterSign exact = new BarterSign.Builder().id("e").owner(java.util.UUID.randomUUID())
                .type(org.fourz.BarterShops.sign.SignType.BARTER).build();
        exact.configureStackableShop(sword, 1); exact.setStackable(false); exact.setNonStackMode(NonStackMode.EXACT);
        BarterSign bin = new BarterSign.Builder().id("b").owner(java.util.UUID.randomUUID())
                .type(org.fourz.BarterShops.sign.SignType.BARTER).build();
        bin.configureStackableShop(sword, 1); bin.setStackable(false); bin.setNonStackMode(NonStackMode.BIN);
        BarterSign stack = new BarterSign.Builder().id("s").owner(java.util.UUID.randomUUID())
                .type(org.fourz.BarterShops.sign.SignType.BARTER).build();
        stack.setStackable(true);
        assertTrue(line3.apply(exact).contains("EXACT"));
        assertTrue(line3.apply(bin).contains("BIN"));
        assertTrue(line3.apply(stack).contains("STACK"));
        for (BarterSign b : new BarterSign[] {exact, bin, stack}) assertFalse(line3.apply(b).contains("UNIQ"));
    }

    @Test
    @DisplayName("#2823: a We Buy shop for a non-stacking item is always Exact, and its chest takes the price item")
    void weBuyIsExact() {
        ItemStack sword = item(Material.DIAMOND_SWORD, 1, null);
        when(sword.clone()).thenReturn(sword);
        ItemStack diamond = item(Material.DIAMOND, 1, null);
        when(diamond.clone()).thenReturn(diamond);
        ItemStack lookAlike = item(Material.DIAMOND_SWORD, 1, null);
        ItemStack dirt = item(Material.DIRT, 1, null);
        when(sword.isSimilar(sword)).thenReturn(true);
        when(diamond.isSimilar(diamond)).thenReturn(true);
        for (NonStackMode stored : new NonStackMode[] {NonStackMode.BIN, null, NonStackMode.EXACT}) {
            BarterSign b = new BarterSign.Builder().id("buy").owner(java.util.UUID.randomUUID())
                    .type(org.fourz.BarterShops.sign.SignType.BUY).build();
            b.configureStackableShop(sword, 1);
            b.setStackable(false);
            b.setNonStackMode(stored);
            b.configurePrice(diamond, 3);
            assertTrue(b.isExactShop(), "stored " + stored);
            assertFalse(b.isBinShop(), "stored " + stored);
            org.fourz.BarterShops.container.validation.ValidationRule rule = b.nonStackRule();
            assertTrue(rule.validate(sword).isValid(), "exact copy");
            assertTrue(rule.validate(diamond).isValid(), "price item");
            assertFalse(rule.validate(lookAlike).isValid(), "look-alike");
            assertFalse(rule.validate(dirt).isValid(), "other item");
        }
        // a selling Exact shop's chest still refuses the price item (the trade puts payment in itself)
        BarterSign sell = new BarterSign.Builder().id("sell").owner(java.util.UUID.randomUUID())
                .type(org.fourz.BarterShops.sign.SignType.SELL).build();
        sell.configureStackableShop(sword, 1); sell.setStackable(false); sell.setNonStackMode(NonStackMode.EXACT);
        sell.configurePrice(diamond, 3);
        assertFalse(sell.nonStackRule().validate(diamond).isValid());
    }
}
