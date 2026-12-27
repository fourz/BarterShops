package org.fourz.BarterShops.sign;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.fourz.BarterShops.shop.ShopMode;
import org.fourz.BarterShops.container.LiveContainer;
import org.fourz.BarterShops.container.ShopContainer;
import org.fourz.BarterShops.container.validation.MultiTypeItemRule;
import org.fourz.BarterShops.container.validation.UnstackableItemOnlyRule;
import org.fourz.BarterShops.sign.api.ISignData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class BarterSign implements ISignData {
    private final String id;
    private final UUID owner;
    private final Location signLocation;
    private volatile int groupId;  // written from DB callbacks by group commands and transfers (#2118)
    private SignType type;
    private Container container;
    private Container shopContainer;
    private ShopContainer shopContainerWrapper;  // Phase 2 Integration: Wrapper for validation
    private ShopMode mode;
    private SignSide signSideDisplayFront;
    private SignSide signSideDisplayBack;

    // Database reference
    private int shopId = -1;  // Database ID for this shop (populated from ShopDataDTO)

    // NEW FIELDS for shop configuration
    private ItemStack itemOffering;  // The specific item to sell (stackable shops only)
    private ItemStack priceItem;     // The payment item required
    private int priceAmount;         // Quantity of payment required
    private boolean isStackable = true;  // Whether this shop is stackable or unstackable
    // Non-stacking shops only (#2845): EXACT or BIN; null = not chosen = BIN (the original spec)
    private org.fourz.BarterShops.shop.NonStackMode nonStackMode = null;
    private boolean typeDetected = false;  // Whether shop type has been auto-detected (locked)
    private boolean isAdmin = false;  // Admin shops have infinite inventory, no chest needed
    // lockedItemType removed - multi-type validation via getAllowedChestTypes() replaces single-type locking
    private List<ItemStack> acceptedPayments = new ArrayList<>();  // Multiple payment options for BARTER mode

    // SESSION-ONLY FIELDS (UI state, NOT persisted to database)
    private boolean ownerPreviewMode = false;  // Owner viewing customer preview
    private int currentPaymentPage = 0;        // Current payment page index (0-based)

    private BarterSign(Builder builder) {
        this.id = builder.id;
        this.owner = builder.owner;
        this.signLocation = builder.signLocation;
        this.groupId = builder.groupId;
        this.type = builder.type;
        this.container = builder.container;
        this.shopContainer = builder.shopContainer;
        this.mode = builder.mode;
        this.signSideDisplayFront = builder.signSideDisplayFront;
        this.signSideDisplayBack = builder.signSideDisplayBack;
    }

    // Getters/Setters
    public String getId() { return id; }
    public UUID getOwner() { return owner; }
    public Location getSignLocation() { return signLocation; }
    public int getGroupId() { return groupId; }
    public void setGroupId(int groupId) { this.groupId = groupId; }
    public SignType getType() { return type; }
    // Resolved from the world on each call: a stored BlockState goes stale when its chunk unloads.
    public Container getContainer() { return LiveContainer.resolve(container); }
    public Container getShopContainer() { return LiveContainer.resolve(shopContainer); }
    /** Location of the shop container, without touching the world (safe in loops and off-thread). */
    public Location getContainerLocation() {
        Container stored = shopContainer != null ? shopContainer : container;
        return stored != null ? stored.getLocation() : null;
    }
    public ShopMode getMode() { return mode; }
    public void setMode(ShopMode mode) { this.mode = mode; }
    public void setType(SignType type) { this.type = type; }
    public SignSide getSignSideDisplayFront() { return signSideDisplayFront; }
    public SignSide getSignSideDisplayBack() { return signSideDisplayBack; }
    public void setSignSideDisplayFront(SignSide side) { this.signSideDisplayFront = side; }
    public void setSignSideDisplayBack(SignSide side) { this.signSideDisplayBack = side; }

    // Database ID accessors
    public int getShopId() { return shopId; }
    public void setShopId(int shopId) { this.shopId = shopId; }

    // Shop container wrapper (Phase 2 Integration)
    public ShopContainer getShopContainerWrapper() { return shopContainerWrapper; }
    public void setShopContainerWrapper(ShopContainer wrapper) { this.shopContainerWrapper = wrapper; }

    /**
     * Returns true if the player is a customer of this shop (not the owner, and in survival mode).
     * Consolidated access-control check — use this instead of inline owner+gamemode checks.
     */
    public boolean isCustomer(Player player) {
        return !owner.equals(player.getUniqueId())
            && player.getGameMode() == GameMode.SURVIVAL;
    }


    // NEW: Item offering configuration
    public ItemStack getItemOffering() { return itemOffering; }
    public ItemStack getPriceItem() { return priceItem; }
    public int getPriceAmount() { return priceAmount; }
    public boolean isStackable() { return isStackable; }
    public void setStackable(boolean stackable) { this.isStackable = stackable; }

    /** The stored mode, or null when never chosen (#2845). */
    public org.fourz.BarterShops.shop.NonStackMode getStoredNonStackMode() { return nonStackMode; }
    public void setNonStackMode(org.fourz.BarterShops.shop.NonStackMode mode) { this.nonStackMode = mode; }
    /**
     * A non-stacking shop that trades only exact copies of its configured item. A "We Buy" shop for a
     * non-stacking item is always exact: buying "any item" makes no sense (#2823, Derek 2026-12-27).
     */
    public boolean isExactShop() {
        return !isStackable && itemOffering != null
                && (nonStackMode == org.fourz.BarterShops.shop.NonStackMode.EXACT || type == SignType.BUY);
    }
    /** A non-stacking shop that sells any item from the chest, picked by the customer. */
    public boolean isBinShop() { return !isStackable && !isExactShop(); }
    public boolean isAdmin() { return isAdmin; }
    public void setAdmin(boolean admin) { this.isAdmin = admin; }

    /**
     * Configures the offering item for stackable shops.
     * Locks the shop type based on the offering item.
     * NOTE: Does NOT lock to single item type. Instead, uses getAllowedChestTypes()
     * to dynamically allow all payment types + offering type.
     */
    public void configureStackableShop(ItemStack itemInHand, int quantity) {
        this.itemOffering = itemInHand.clone();
        this.itemOffering.setAmount(quantity);

        // Lock shop type based on offering item
        boolean itemIsStackable = isItemStackable(itemInHand);
        setStackable(itemIsStackable);
        setTypeDetected(true); // Lock the type
    }

    /**
     * Configures price for the shop.
     * CRITICAL: Also populates acceptedPayments for BUY/SELL shops.
     */
    public void configurePrice(ItemStack paymentItem, int amount) {
        if (paymentItem != null) {
            this.priceItem = paymentItem.clone();
            this.priceItem.setAmount(1); // Store single item, amount separate

            // CRITICAL FIX: Populate acceptedPayments for BUY/SELL shops
            // This ensures getPaymentAmount() and isPaymentAccepted() work correctly
            if (type != SignType.BARTER) {
                acceptedPayments.clear();
                ItemStack payment = paymentItem.clone();
                payment.setAmount(amount);
                acceptedPayments.add(payment);
            }
        } else {
            this.priceItem = null;
            if (type != SignType.BARTER) {
                acceptedPayments.clear();
            }
        }
        this.priceAmount = amount;
    }

    /**
     * Adds a payment option for BARTER shops.
     */
    public void addPaymentOption(ItemStack paymentItem, int amount) {
        if (paymentItem == null) return;

        ItemStack payment = paymentItem.clone();
        payment.setAmount(amount);

        // Replace an existing option for the same item (not just the same material, so a
        // shop can accept two different potions)
        acceptedPayments.removeIf(p -> p.isSimilar(paymentItem));

        acceptedPayments.add(payment);
    }

    /**
     * Removes the payment option matching this item.
     */
    public boolean removePaymentOption(ItemStack paymentItem) {
        if (paymentItem == null) return false;
        return acceptedPayments.removeIf(p -> p.isSimilar(paymentItem));
    }

    /**
     * Clears all payment options.
     */
    public void clearPaymentOptions() {
        acceptedPayments.clear();
    }

    /**
     * Gets the list of accepted payment options for BARTER mode.
     */
    public List<ItemStack> getAcceptedPayments() {
        return new ArrayList<>(acceptedPayments);
    }

    /**
     * Checks if a payment item is accepted.
     */
    public boolean isPaymentAccepted(ItemStack paymentItem) {
        if (paymentItem == null) return false;

        // For BUY/SELL modes, check single priceItem
        if (type != SignType.BARTER) {
            return priceItem != null && priceItem.isSimilar(paymentItem);
        }

        // For BARTER mode, the held item must be the configured item, not just the same
        // material: a water bottle is not a Strength II potion (#2116)
        return findPaymentOption(paymentItem).isPresent();
    }

    /**
     * Returns the configured payment option matching this item (isSimilar: type and meta,
     * ignoring amount).
     */
    public Optional<ItemStack> findPaymentOption(ItemStack paymentItem) {
        if (paymentItem == null) return Optional.empty();
        return acceptedPayments.stream()
            .filter(p -> p != null && p.isSimilar(paymentItem))
            .findFirst()
            .map(ItemStack::clone);
    }

    /**
     * Gets the payment amount for the option matching this item, or 0.
     * CRITICAL FIX: Fallback to priceItem for BUY/SELL shops if acceptedPayments empty.
     */
    public int getPaymentAmount(ItemStack paymentItem) {
        if (paymentItem == null) return 0;
        int amount = findPaymentOption(paymentItem).map(ItemStack::getAmount).orElse(0);

        // Fallback for BUY/SELL shops if acceptedPayments not populated
        if (amount == 0 && type != SignType.BARTER && priceItem != null
                && priceItem.isSimilar(paymentItem)) {
            return priceAmount;
        }

        return amount;
    }

    /**
     * Gets all item types that should be allowed in the shop chest.
     * Includes: offering item + all payment option items.
     * This allows owners to restock offerings AND customers to deposit payments.
     *
     * @return Set of allowed material types for chest contents
     */
    public Set<Material> getAllowedChestTypes() {
        Set<Material> allowedTypes = new HashSet<>();
        // CRITICAL FIX: Ensure acceptedPayments is populated for legacy shops
        ensurePaymentListPopulated();


        // Allow offering item (for owner restocking)
        if (itemOffering != null) {
            allowedTypes.add(itemOffering.getType());
        }

        // Allow all payment items (for customer payments)
        for (ItemStack payment : acceptedPayments) {
            if (payment != null) {
                allowedTypes.add(payment.getType());
            }
        }

        return allowedTypes;
    }

    /**
     * Updates the ShopContainerWrapper's validation rules based on current configuration.
     * Call this whenever shop configuration changes (offering, payments, etc).
     * CRITICAL: Must be called after payment options are added.
     */
    public void updateValidationRules() {
        if (shopContainerWrapper == null) {
            return; // Container not yet created
        }

        // Clear old rules
        shopContainerWrapper.clearValidationRules();

        // Re-add rules based on current configuration
        if (isStackable()) {
            Set<Material> allowedTypes = getAllowedChestTypes();
            if (!allowedTypes.isEmpty()) {
                shopContainerWrapper.addValidationRule(
                    new org.fourz.BarterShops.container.validation.MultiTypeItemRule(allowedTypes)
                );
            }
        } else {
            shopContainerWrapper.addValidationRule(nonStackRule());
        }
    }

    /** The chest rule for a non-stacking shop: exact copies only (EXACT) or any single piece (BIN). */
    public org.fourz.BarterShops.container.validation.ValidationRule nonStackRule() {
        if (isExactShop()) {
            // A We Buy chest also holds the price the shop pays with (#2823)
            return type == SignType.BUY && priceItem != null
                    ? new org.fourz.BarterShops.container.validation.ExactItemRule(itemOffering, priceItem)
                    : new org.fourz.BarterShops.container.validation.ExactItemRule(itemOffering);
        }
        return new org.fourz.BarterShops.container.validation.UnstackableItemOnlyRule();
    }

    /**
     * Checks if shop is fully configured and ready to activate.
     * Configuration depends on shop type:
     * - BARTER: Must have offering and at least one payment option
     * - BUY/SELL: Must have offering and price configured
     */
    public boolean isConfigured() {
        // Must have offering item set
        if (itemOffering == null) return false;

        // Payment configuration depends on type
        return switch(type) {
            case BARTER -> !acceptedPayments.isEmpty();
            case BUY, SELL -> priceItem != null && priceAmount > 0;
        };
    }

    /**
     * Detects if an ItemStack is stackable (can stack in inventory).
     * Stackable items have maxStackSize > 1
     */
    public static boolean isItemStackable(ItemStack item) {
        // #2845: a custom model, name or lore makes an item a single piece for shops (hats)
        return org.fourz.BarterShops.shop.ShopItemRules.isShopStackable(item);
    }

    /**
     * Detects if first item in chest is stackable and sets shop type accordingly.
     * Only sets type on first detection - type is locked after initial detection.
     * Validation rules are derived from getAllowedChestTypes() (multi-type system).
     * Returns true if type was set, false if chest is empty, type already locked, or no detection needed.
     */
    public boolean detectAndSetTypeFromChest() {
        // Type is locked after first detection - only deletion resets it
        if (typeDetected) {
            return false;
        }

        Container container = getShopContainer();
        if (container == null) {
            container = getContainer();
        }
        if (container == null) {
            return false;
        }

        // Find first non-air item
        for (ItemStack item : container.getInventory().getContents()) {
            if (item != null && !item.getType().isAir()) {
                // Set shop type based on item stackability
                boolean itemIsStackable = isItemStackable(item);
                setStackable(itemIsStackable);
                typeDetected = true;  // Lock the type
                return true;
            }
        }
        return false;
    }

    /**
     * Resets type detection flag (called when shop is deleted/recreated).
     */
    public void resetTypeDetection() {
        typeDetected = false;
    }

    /**
     * Returns true if shop type has been detected and locked.
     */
    public boolean isTypeDetected() {
        return typeDetected;
    }

    /**
     * Sets whether this shop's type (stackable/unstackable) has been detected and locked.
     */
    public void setTypeDetected(boolean detected) {
        this.typeDetected = detected;
    }

    /**
     * Returns the stackable mode for this shop (set manually or from chest).
     * This is the stored flag, not dynamically detected.
     */
    public boolean getShopStackableMode() {
        return isStackable;
    }

    /**
     * Session-only fields for customer UI pagination
     */
    public boolean isOwnerPreviewMode() {
        return ownerPreviewMode;
    }

    public void setOwnerPreviewMode(boolean previewMode) {
        this.ownerPreviewMode = previewMode;
    }

    public int getCurrentPaymentPage() {
        return currentPaymentPage;
    }

    /**
     * Sets the current payment page with wraparound using Math.floorMod().
     * Negative indices wrap correctly (e.g., -1 becomes last page).
     *
     * For multi-payment shops, pages include:
     * - Page 0: Summary (shows "page 1 of N")
     * - Pages 1 to N: Individual payment options (shows "page 2-N of N")
     * Total pages = acceptedPayments.size() + 1
     */
    public void setCurrentPaymentPage(int page) {
        if (acceptedPayments.size() <= 1) {
            this.currentPaymentPage = 0; // Single payment or empty: no pagination
        } else {
            // Multi-payment: wrap at totalPages = payments + 1 (summary + N payments)
            int totalPages = acceptedPayments.size() + 1;
            this.currentPaymentPage = Math.floorMod(page, totalPages);
        }
    }

    /**
     * Advances to the next payment page with wraparound.
     */
    public void incrementPaymentPage() {
        setCurrentPaymentPage(currentPaymentPage + 1);
    }

    /**
     * Resets customer view state (called when shop configuration changes).
     * Resets both owner preview mode and pagination to defaults.
     */
    public void resetCustomerViewState() {
        ownerPreviewMode = false;
        currentPaymentPage = 0;
    }

    /**
     * Migration fix for legacy shops created before acceptedPayments list was auto-populated.
     * If acceptedPayments is empty but priceItem is set (BUY/SELL shop), populate it automatically.
     * This ensures validation and auto-exchange work correctly for existing shops.
     * Called by getAllowedChestTypes() to ensure payment list is always valid.
     */
    private void ensurePaymentListPopulated() {
        if (acceptedPayments.isEmpty() && type != SignType.BARTER && priceItem != null && priceAmount > 0) {
            ItemStack payment = priceItem.clone();
            payment.setAmount(priceAmount);
            acceptedPayments.add(payment);
        }
    }

    public static class Builder {
        private String id;
        private UUID owner;
        private Location signLocation;
        private int groupId;
        private SignType type;
        private Container container;
        private Container shopContainer;
        private ShopMode mode = ShopMode.SETUP;
        private SignSide signSideDisplayFront;
        private SignSide signSideDisplayBack;

        public Builder id(String id) { this.id = id; return this; }
        public Builder owner(UUID owner) { this.owner = owner; return this; }
        public Builder signLocation(Location signLocation) { this.signLocation = signLocation; return this; }
        public Builder groupId(int groupId) { this.groupId = groupId; return this; }
        public Builder type(SignType type) { this.type = type; return this; }
        public Builder container(Container container) {
            this.container = container;
            return this;
        }

        public Builder shopContainer(Container container) {
            this.shopContainer = container;
            return this;
        }

        public Builder mode(ShopMode mode) { this.mode = mode; return this; }
        public Builder signSideDisplayFront(SignSide side) {
            this.signSideDisplayFront = side;
            return this;
        }

        public Builder signSideDisplayBack(SignSide side) {
            this.signSideDisplayBack = side;
            return this;
        }

        public BarterSign build() {
            return new BarterSign(this);
        }
    }
}
