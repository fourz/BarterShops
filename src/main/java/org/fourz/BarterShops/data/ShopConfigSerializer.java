package org.fourz.BarterShops.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Serializes and deserializes ItemStack and shop configuration for database persistence.
 * Handles conversion to/from JSON format using String-based maps for flexibility.
 */
public class ShopConfigSerializer {

    /** No HTML escaping: the b64 field keeps its '=' padding as written (older readers take it raw). */
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /**
     * Serialize an ItemStack to JSON (#2819: valid JSON, built with Gson).
     * {@code {"type","amount","b64","meta":{"displayName","lore","enchants":{"sharpness":3},"storedEnchants":{"mending":1}}}}.
     * b64 is the full-fidelity copy that {@link #deserializeItemStack} prefers; the readable fields are for the WebUI.
     * Rows written before 1.1.47 had {@code "enchants":{"sharpness:3"}} (not JSON); they still load.
     */
    public static String serializeItemStack(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return null;
        }
        String displayName = null;
        List<String> lore = null;
        Map<String, Integer> enchants = null;
        Map<String, Integer> stored = null;
        boolean hasMeta = false;
        if (item.hasItemMeta()) {
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                hasMeta = true;
                if (meta.hasDisplayName()) displayName = meta.getDisplayName();
                if (meta.hasLore() && meta.getLore() != null) lore = meta.getLore();
                if (meta.hasEnchants()) enchants = enchantKeys(meta.getEnchants());
                // Books keep their enchantments apart; getEnchants() does not list them (#2819).
                if (meta instanceof EnchantmentStorageMeta book && book.hasStoredEnchants()) {
                    stored = enchantKeys(book.getStoredEnchants());
                }
            }
        }
        return toJson(item.getType().name(), item.getAmount(), encodeFull(item), hasMeta, displayName, lore, enchants, stored);
    }

    /** "minecraft:sharpness" -> "sharpness", in the map's order. */
    private static Map<String, Integer> enchantKeys(Map<Enchantment, Integer> map) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (map == null) return out;
        for (Map.Entry<Enchantment, Integer> e : map.entrySet()) {
            out.put(e.getKey().getKey().getKey(), e.getValue());
        }
        return out;
    }

    /** The JSON form from plain values. Field order as before 1.1.47; empty meta is written as before. */
    static String toJson(String type, int amount, String b64, boolean hasMeta, String displayName, List<String> lore,
                         Map<String, Integer> enchants, Map<String, Integer> storedEnchants) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("amount", amount);
        if (b64 != null) o.addProperty("b64", b64);
        if (hasMeta) {
            JsonObject meta = new JsonObject();
            if (displayName != null) meta.addProperty("displayName", displayName);
            if (lore != null) {
                JsonArray arr = new JsonArray();
                for (String line : lore) arr.add(line);
                meta.add("lore", arr);
            }
            if (enchants != null && !enchants.isEmpty()) meta.add("enchants", intMap(enchants));
            if (storedEnchants != null && !storedEnchants.isEmpty()) meta.add("storedEnchants", intMap(storedEnchants));
            o.add("meta", meta);
        }
        return GSON.toJson(o);
    }

    private static JsonObject intMap(Map<String, Integer> map) {
        JsonObject o = new JsonObject();
        map.forEach(o::addProperty);
        return o;
    }

    /**
     * Deserialize an ItemStack from JSON string representation.
     * Reconstructs: type, amount, durability, enchantments, lore, custom name.
     */
    public static ItemStack deserializeItemStack(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }

        // Valid JSON (1.1.47+, and old rows without enchantments): read it as JSON, so escaped quotes
        // in names and lore come back right. Old rows with "enchants":{"sharpness:3"} are not JSON and
        // take the text path below.
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonObject()) {
                ItemStack fromJson = fromJsonObject(parsed.getAsJsonObject());
                if (fromJson != null) return fromJson;
            }
        } catch (RuntimeException notJson) {
            // fall through to the legacy text reader
        }

        try {
            // Legacy text reader (rows written before 1.1.47)
            // Extract type
            String typeStr = extractJsonString(json, "\"type\":\"", "\"");
            if (typeStr == null || typeStr.isEmpty()) {
                return null;
            }

            Material type = Material.valueOf(typeStr);
            int amount = extractJsonInt(json, "\"amount\":");

            String full = extractJsonString(json, "\"b64\":\"", "\"");
            if (full != null && !full.isEmpty()) {
                ItemStack restored = decodeFull(full);
                if (restored != null && restored.getType() == type) {
                    restored.setAmount(Math.max(1, amount));
                    return restored;
                }
            }

            ItemStack item = new ItemStack(type, Math.max(1, amount));

            // Try to reconstruct meta if present
            if (json.contains("\"meta\":{")) {
                ItemMeta meta = item.getItemMeta();
                if (meta != null) {
                    // Extract display name if present
                    String displayName = extractJsonString(json, "\"displayName\":\"", "\"");
                    if (displayName != null && !displayName.isEmpty()) {
                        meta.setDisplayName(displayName);
                    }

                    // Extract lore if present
                    if (json.contains("\"lore\":[")) {
                        List<String> lore = extractJsonLore(json);
                        if (!lore.isEmpty()) {
                            meta.setLore(lore);
                        }
                    }

                    item.setItemMeta(meta);
                }
            }

            return item;

        } catch (Exception e) {
            // Fallback: return null if parsing fails
            return null;
        }
    }

    /** A parsed JSON item: b64 first, as the text reader does; else type, amount, name and lore. */
    private static ItemStack fromJsonObject(JsonObject o) {
        if (!o.has("type") || !o.get("type").isJsonPrimitive()) return null;
        Material type;
        try {
            type = Material.valueOf(o.get("type").getAsString());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
        int amount = o.has("amount") && o.get("amount").isJsonPrimitive() ? o.get("amount").getAsInt() : 0;
        if (o.has("b64") && o.get("b64").isJsonPrimitive()) {
            ItemStack restored = decodeFull(o.get("b64").getAsString());
            if (restored != null && restored.getType() == type) {
                restored.setAmount(Math.max(1, amount));
                return restored;
            }
        }
        ItemStack item = new ItemStack(type, Math.max(1, amount));
        if (o.has("meta") && o.get("meta").isJsonObject()) {
            JsonObject m = o.getAsJsonObject("meta");
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                if (m.has("displayName") && m.get("displayName").isJsonPrimitive()) {
                    meta.setDisplayName(m.get("displayName").getAsString());
                }
                if (m.has("lore") && m.get("lore").isJsonArray()) {
                    List<String> lore = new ArrayList<>();
                    for (JsonElement line : m.getAsJsonArray("lore")) lore.add(line.getAsString());
                    if (!lore.isEmpty()) meta.setLore(lore);
                }
                item.setItemMeta(meta);
            }
        }
        return item;
    }

    /**
     * Serialize a list of ItemStacks to JSON array string.
     */
    public static String serializeItemStackList(List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }

        // Joined, so a null or air item at the end leaves no trailing comma (#2819).
        StringJoiner sj = new StringJoiner(",", "[", "]");
        for (ItemStack item : items) {
            String serialized = serializeItemStack(item);
            if (serialized != null) sj.add(serialized);
        }
        return sj.toString();
    }

    /**
     * Deserialize a list of ItemStacks from JSON array string.
     */
    public static List<ItemStack> deserializeItemStackList(String json) {
        List<ItemStack> items = new ArrayList<>();
        if (json == null || json.isEmpty() || json.equals("[]")) {
            return items;
        }

        // Valid JSON array: one element per item; a '{' inside a name cannot split an item (#2819).
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonArray()) {
                for (JsonElement el : parsed.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    ItemStack item = deserializeItemStack(GSON.toJson(el));
                    if (item != null) items.add(item);
                }
                return items;
            }
        } catch (RuntimeException notJson) {
            items.clear();   // legacy rows: brace splitting below
        }

        try {
            // Legacy array parsing (rows written before 1.1.47) - split by objects
            int depth = 0;
            int start = -1;

            for (int i = 0; i < json.length(); i++) {
                char c = json.charAt(i);

                if (c == '{') {
                    if (depth == 0) start = i;
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0 && start != -1) {
                        String itemJson = json.substring(start, i + 1);
                        ItemStack item = deserializeItemStack(itemJson);
                        if (item != null) {
                            items.add(item);
                        }
                        start = -1;
                    }
                }
            }

            return items;

        } catch (Exception e) {
            return items;
        }
    }

    /** Bukkit's own ItemStack serialization, Base64-wrapped so it is safe inside the JSON string. */
    private static String encodeFull(ItemStack item) {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("item", item);
            return Base64.getEncoder().encodeToString(yaml.saveToString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            // No server runtime (unit tests) or an unserializable meta - the readable fields still apply
            return null;
        }
    }

    private static ItemStack decodeFull(String encoded) {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
            return yaml.getItemStack("item");
        } catch (Throwable t) {
            return null;
        }
    }

    // ========================================================
    // Helper methods for JSON parsing
    // ========================================================

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String extractJsonString(String json, String key, String endDelim) {
        int startIdx = json.indexOf(key);
        if (startIdx == -1) return null;

        startIdx += key.length();
        int endIdx = json.indexOf(endDelim, startIdx);
        if (endIdx == -1) return null;

        return json.substring(startIdx, endIdx);
    }

    private static int extractJsonInt(String json, String key) {
        try {
            int startIdx = json.indexOf(key);
            if (startIdx == -1) return 0;

            startIdx += key.length();
            int endIdx = startIdx;

            while (endIdx < json.length() && Character.isDigit(json.charAt(endIdx))) {
                endIdx++;
            }

            if (endIdx > startIdx) {
                return Integer.parseInt(json.substring(startIdx, endIdx));
            }
        } catch (Exception e) {
            // Fall through
        }
        return 0;
    }

    private static List<String> extractJsonLore(String json) {
        List<String> lore = new ArrayList<>();
        try {
            int startIdx = json.indexOf("\"lore\":[");
            if (startIdx == -1) return lore;

            startIdx += "\"lore\":[".length();
            int endIdx = json.indexOf("]", startIdx);
            if (endIdx == -1) return lore;

            String loreStr = json.substring(startIdx, endIdx);

            // Split by quoted strings
            StringBuilder current = new StringBuilder();
            boolean inString = false;
            boolean escaped = false;

            for (int i = 0; i < loreStr.length(); i++) {
                char c = loreStr.charAt(i);

                if (escaped) {
                    current.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    current.append(c);
                    escaped = true;
                } else if (c == '"') {
                    if (inString) {
                        lore.add(current.toString());
                        current = new StringBuilder();
                        inString = false;
                    } else {
                        inString = true;
                    }
                } else if (inString) {
                    current.append(c);
                }
            }
        } catch (Exception e) {
            // Fall through
        }
        return lore;
    }
}
