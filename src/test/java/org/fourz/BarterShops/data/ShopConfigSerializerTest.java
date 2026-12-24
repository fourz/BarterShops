package org.fourz.BarterShops.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** #2819: shop items are stored as valid JSON; rows in the old form still load. */
class ShopConfigSerializerTest {

    private MockedStatic<Bukkit> bukkit;
    private ItemMeta producedMeta;

    @BeforeEach
    void bukkitItemFactory() {
        // new ItemStack(...).getItemMeta() needs Bukkit's item factory; give it a mock meta.
        producedMeta = mock(ItemMeta.class);
        ItemFactory factory = mock(ItemFactory.class);
        when(factory.getItemMeta(any())).thenReturn(producedMeta);
        when(factory.isApplicable(any(ItemMeta.class), any(Material.class))).thenReturn(true);
        when(factory.asMetaFor(any(ItemMeta.class), any(Material.class))).thenAnswer(i -> i.getArgument(0));
        when(factory.equals(any(ItemMeta.class), any())).thenReturn(false);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(factory);
        // Enchantment's static fields read Bukkit's registries when the class loads.
        bukkit.when(() -> Bukkit.getRegistry(any())).thenAnswer(i -> mock(Registry.class));
    }

    @AfterEach
    void close() {
        bukkit.close();
    }

    /** Strict parse: throws on anything that is not JSON, and on trailing text. */
    private static JsonElement strict(String json) throws IOException {
        JsonReader r = new JsonReader(new StringReader(json));
        r.setLenient(false);
        JsonElement e = JsonParser.parseReader(r);
        assertEquals(JsonToken.END_DOCUMENT, r.peek(), "trailing text after the JSON value");
        return e;
    }

    private static Enchantment enchant(String key) {
        Enchantment e = mock(Enchantment.class);
        when(e.getKey()).thenReturn(NamespacedKey.minecraft(key));
        return e;
    }

    private static ItemStack itemWith(Material type, int amount, ItemMeta meta) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(type);
        when(item.getAmount()).thenReturn(amount);
        when(item.hasItemMeta()).thenReturn(meta != null);
        when(item.getItemMeta()).thenReturn(meta);
        return item;
    }

    @Test
    void enchantedSwordIsValidJsonWithNumbers() throws IOException {
        ItemMeta meta = mock(ItemMeta.class);
        Map<Enchantment, Integer> ench = new LinkedHashMap<>();
        ench.put(enchant("sharpness"), 3);
        ench.put(enchant("unbreaking"), 2);
        when(meta.hasEnchants()).thenReturn(true);
        when(meta.getEnchants()).thenReturn(ench);

        String json = ShopConfigSerializer.serializeItemStack(itemWith(Material.DIAMOND_SWORD, 1, meta));
        JsonObject o = strict(json).getAsJsonObject();
        assertEquals("DIAMOND_SWORD", o.get("type").getAsString());
        assertEquals(1, o.get("amount").getAsInt());
        JsonObject e = o.getAsJsonObject("meta").getAsJsonObject("enchants");
        assertEquals(3, e.get("sharpness").getAsInt());
        assertEquals(2, e.get("unbreaking").getAsInt());
        assertTrue(json.indexOf("\"type\"") < json.indexOf("\"amount\""), "field order kept: type, amount, ...");
    }

    @Test
    void enchantedBookWritesStoredEnchants() throws IOException {
        EnchantmentStorageMeta book = mock(EnchantmentStorageMeta.class);
        when(book.hasStoredEnchants()).thenReturn(true);
        Enchantment mending = enchant("mending");   // outside the when(...): no nested stubbing
        when(book.getStoredEnchants()).thenReturn(Map.of(mending, 1));

        JsonObject o = strict(ShopConfigSerializer.serializeItemStack(itemWith(Material.ENCHANTED_BOOK, 1, book))).getAsJsonObject();
        JsonObject meta = o.getAsJsonObject("meta");
        assertEquals(1, meta.getAsJsonObject("storedEnchants").get("mending").getAsInt());
        assertFalse(meta.has("enchants"), "a book's own enchant list is empty");
    }

    @Test
    void quotesAndNewlinesInNameAndLoreRoundTrip() throws IOException {
        ItemMeta meta = mock(ItemMeta.class);
        String name = "The \"Big\" {Axe} \\ of C=3";
        List<String> lore = List.of("Line \"one\"", "two\nlines", "{braces}, [brackets]");
        when(meta.hasDisplayName()).thenReturn(true);
        when(meta.getDisplayName()).thenReturn(name);
        when(meta.hasLore()).thenReturn(true);
        when(meta.getLore()).thenReturn(lore);

        String json = ShopConfigSerializer.serializeItemStack(itemWith(Material.IRON_AXE, 1, meta));
        JsonObject m = strict(json).getAsJsonObject().getAsJsonObject("meta");
        assertEquals(name, m.get("displayName").getAsString());
        assertEquals(3, m.getAsJsonArray("lore").size());
        assertTrue(json.contains("C=3"), "no HTML escaping (= stays =)");

        ItemStack back = ShopConfigSerializer.deserializeItemStack(json);
        assertNotNull(back);
        assertEquals(Material.IRON_AXE, back.getType());
        verify(producedMeta).setDisplayName(name);
        verify(producedMeta).setLore(lore);
    }

    @Test
    void b64KeepsItsPaddingUnescaped() throws IOException {
        String json = ShopConfigSerializer.toJson("OAK_LOG", 64, "aXRlbQ==", false, null, null, null, null);
        assertEquals("aXRlbQ==", strict(json).getAsJsonObject().get("b64").getAsString());
        assertTrue(json.contains("\"b64\":\"aXRlbQ==\""), "the raw text keeps '=' for older readers");
    }

    @Test
    void oldRowWithInvalidEnchantFormStillLoads() {
        // Written by 1.1.46 and earlier: not JSON.
        String old = "{\"type\":\"DIAMOND_SWORD\",\"amount\":1,\"meta\":{\"displayName\":\"Old Blade\",\"enchants\":{\"sharpness:3\",\"unbreaking:2\"}}}";
        assertThrows(Exception.class, () -> strict(old));
        ItemStack back = ShopConfigSerializer.deserializeItemStack(old);
        assertNotNull(back);
        assertEquals(Material.DIAMOND_SWORD, back.getType());
        assertEquals(1, back.getAmount());
        verify(producedMeta).setDisplayName("Old Blade");
    }

    @Test
    void oldRowWithoutMetaLoads() {
        ItemStack back = ShopConfigSerializer.deserializeItemStack("{\"type\":\"OAK_LOG\",\"amount\":64}");
        assertNotNull(back);
        assertEquals(Material.OAK_LOG, back.getType());
        assertEquals(64, back.getAmount());
    }

    @Test
    void listHasNoTrailingCommaWhenTheLastItemIsSkipped() throws IOException {
        List<ItemStack> items = new ArrayList<>(Arrays.asList(itemWith(Material.DIAMOND, 2, null), null));
        String json = ShopConfigSerializer.serializeItemStackList(items);
        assertEquals(1, strict(json).getAsJsonArray().size());
    }

    @Test
    void listWithBracesInANameReadsBothItems() throws IOException {
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasDisplayName()).thenReturn(true);
        when(meta.getDisplayName()).thenReturn("Token {rare} }");
        String json = ShopConfigSerializer.serializeItemStackList(List.of(
                itemWith(Material.EMERALD, 3, meta), itemWith(Material.DIAMOND, 2, null)));
        strict(json);
        List<ItemStack> back = ShopConfigSerializer.deserializeItemStackList(json);
        assertEquals(2, back.size());
        assertEquals(Material.EMERALD, back.get(0).getType());
        assertEquals(Material.DIAMOND, back.get(1).getType());
    }

    @Test
    void oldListFormStillLoads() {
        String old = "[{\"type\":\"DIAMOND\",\"amount\":2},{\"type\":\"GOLD_INGOT\",\"amount\":5,\"meta\":{\"enchants\":{\"luck:1\"}}}]";
        List<ItemStack> back = ShopConfigSerializer.deserializeItemStackList(old);
        assertEquals(2, back.size());
        assertEquals(Material.GOLD_INGOT, back.get(1).getType());
        assertEquals(5, back.get(1).getAmount());
    }

    @Test
    void liveRowFromEventStillLoads() {
        // shop_config_offering of Event shop 10 (ex-prod 5), 2026-12-24, b64 kept as stored.
        String row = "{\"type\":\"OAK_LOG\",\"amount\":64,\"b64\":\"aXRlbToKICA9PTogb3JnLmJ1a2tpdC5pbnZlbnRvcnkuSXRlbVN0YWNrCiAgRGF0YVZlcnNpb246IDUwMjMKICBpZDogbWluZWNyYWZ0Om9ha19sb2cKICBjb3VudDogNjQKICBzY2hlbWFfdmVyc2lvbjogMQo=\"}";
        ItemStack back = ShopConfigSerializer.deserializeItemStack(row);
        assertNotNull(back);
        assertEquals(Material.OAK_LOG, back.getType());
        assertEquals(64, back.getAmount());
    }
}
