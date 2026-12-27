package org.fourz.BarterShops.trade;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.fourz.BarterShops.BarterShops;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The menu a customer uses to pick an item in a BIN shop (#2845).
 *
 * <p>Shows the shop's stock (copies, never the real stacks) 45 to a page, with arrows for more pages
 * and the price in the bottom row. Every click is cancelled, so nothing can be taken from the menu;
 * a click on an item closes it and hands a single copy of that exact item to the caller, which opens
 * the usual confirm menu. The trade engine then removes exactly that item (isSimilar), so stock that
 * changed in between is refused there ("Out of stock").
 */
public class BinPickerGUI implements Listener {

    public static final String TITLE_PREFIX = "Pick an item";
    private static final int SIZE = 54;
    private static final int PER_PAGE = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_PRICE = 49;
    private static final int SLOT_NEXT = 53;

    private final BarterShops plugin;
    private final LogManager logger;
    private final Map<UUID, PickSession> sessions = new HashMap<>();

    public BinPickerGUI(BarterShops plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "BinPickerGUI");
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    /**
     * Opens the picker.
     *
     * @param stock     the items on offer (copies are shown; the list itself is copied)
     * @param priceText the price, e.g. "5x Diamond"
     * @param onPick    called on the main thread with one copy (amount 1) of the picked item
     */
    public void open(Player player, List<ItemStack> stock, String priceText, Consumer<ItemStack> onPick) {
        List<ItemStack> copy = new ArrayList<>();
        for (ItemStack item : stock) {
            if (item != null && item.getType() != Material.AIR) copy.add(item.clone());
        }
        PickSession session = new PickSession(copy, priceText, onPick);
        sessions.put(player.getUniqueId(), session);
        render(player, session);
    }

    private void render(Player player, PickSession session) {
        int pages = session.pages();
        String title = TITLE_PREFIX + (pages > 1 ? " (" + (session.page + 1) + "/" + pages + ")" : "");
        Inventory gui = Bukkit.createInventory(null, SIZE, title);
        int start = session.page * PER_PAGE;
        for (int i = 0; i < PER_PAGE && start + i < session.stock.size(); i++) {
            gui.setItem(i, session.stock.get(start + i).clone());
        }
        if (session.page > 0) gui.setItem(SLOT_PREV, label(Material.ARROW, ChatColor.YELLOW + "Previous page"));
        if (session.page < pages - 1) gui.setItem(SLOT_NEXT, label(Material.ARROW, ChatColor.YELLOW + "Next page"));
        gui.setItem(SLOT_PRICE, label(Material.GOLD_NUGGET, ChatColor.GOLD + "Price: " + session.priceText,
                ChatColor.GRAY + "Click an item to buy it"));
        session.rendering = true;               // a page change reopens; ignore that close
        player.openInventory(gui);
        session.rendering = false;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        PickSession session = sessions.get(player.getUniqueId());
        if (session == null || !event.getView().getTitle().startsWith(TITLE_PREFIX)) return;
        event.setCancelled(true);              // nothing leaves the menu by clicking
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= SIZE) return;  // the player's own inventory below
        if (slot == SLOT_PREV && session.page > 0) {
            session.page--;
            render(player, session);
            return;
        }
        if (slot == SLOT_NEXT && session.page < session.pages() - 1) {
            session.page++;
            render(player, session);
            return;
        }
        if (slot >= PER_PAGE) return;
        int index = session.page * PER_PAGE + slot;
        if (index >= session.stock.size()) return;
        ItemStack picked = session.stock.get(index).clone();
        picked.setAmount(1);
        sessions.remove(player.getUniqueId());
        player.closeInventory();
        logger.debug(player.getName() + " picked " + picked.getType() + " from a bin");
        // Next tick: open the confirm menu after this one has closed
        Bukkit.getScheduler().runTask(plugin, () -> session.onPick.accept(picked));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && sessions.containsKey(player.getUniqueId())
                && event.getView().getTitle().startsWith(TITLE_PREFIX)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        PickSession session = sessions.get(player.getUniqueId());
        if (session != null && !session.rendering && event.getView().getTitle().startsWith(TITLE_PREFIX)) {
            sessions.remove(player.getUniqueId());   // closed without a pick: nothing happens
        }
    }

    public void shutdown() {
        HandlerList.unregisterAll(this);
        sessions.clear();
    }

    private static ItemStack label(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (lore.length > 0) meta.setLore(List.of(lore));
            item.setItemMeta(meta);
        }
        return item;
    }

    private static final class PickSession {
        final List<ItemStack> stock;
        final String priceText;
        final Consumer<ItemStack> onPick;
        int page = 0;
        boolean rendering = false;

        PickSession(List<ItemStack> stock, String priceText, Consumer<ItemStack> onPick) {
            this.stock = stock;
            this.priceText = priceText;
            this.onPick = onPick;
        }

        int pages() {
            return Math.max(1, (stock.size() + PER_PAGE - 1) / PER_PAGE);
        }
    }
}
