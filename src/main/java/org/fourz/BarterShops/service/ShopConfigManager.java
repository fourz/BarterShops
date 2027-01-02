package org.fourz.BarterShops.service;

import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.data.dto.ShopDataDTO;
import org.fourz.BarterShops.data.repository.IShopRepository;
import org.fourz.BarterShops.sign.BarterSign;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.concurrent.CompletableFuture;

/**
 * Manages persistence of BarterSign configuration to database.
 * Saves offering items, prices, and payment options asynchronously.
 */
public class ShopConfigManager {

    private final BarterShops plugin;
    private final IShopRepository repository;
    private final LogManager logger;

    public ShopConfigManager(BarterShops plugin, IShopRepository repository) {
        this.plugin = plugin;
        this.repository = repository;
        this.logger = LogManager.getInstance(plugin, "ShopConfigManager");
    }

    /**
     * Save BarterSign configuration to database.
     * Called after owner makes configuration changes (setting offering, price, payments).
     * Loads existing shop data first, updates only configuration fields, then saves.
     * Runs asynchronously to avoid blocking the server thread.
     *
     * @param barterSign The BarterSign with updated configuration
     * @param shopId The database shop ID to update
     * @return CompletableFuture that completes when save is done
     */
    public CompletableFuture<Void> saveSignConfiguration(BarterSign barterSign, int shopId) {
        return saveSignConfiguration(barterSign, shopId, null);
    }

    /**
     * As {@link #saveSignConfiguration(BarterSign, int)}, with the player who made the change, for the
     * listing history (#2902). Null when no player is known (a repair at load, a container event).
     */
    public CompletableFuture<Void> saveSignConfiguration(BarterSign barterSign, int shopId, java.util.UUID changedBy) {
        if (shopId <= 0) {
            logger.debug("Cannot save config for shop with ID: " + shopId);
            return CompletableFuture.completedFuture(null);
        }

        // Load existing shop data from database to preserve required fields (ownerUuid, shopName, locations, etc.)
        return repository.findById(shopId)
                .thenCompose(existingShop -> {
                    if (existingShop.isEmpty()) {
                        logger.debug("Cannot save config for shop ID " + shopId + ": shop not found in database");
                        return CompletableFuture.completedFuture(null);
                    }

                    ShopDataDTO existing = existingShop.get();

                    // Build new DTO preserving all existing shop data, updating only configuration fields
                    ShopDataDTO.Builder builder = ShopDataDTO.builder()
                            .shopId(existing.shopId())
                            .ownerUuid(existing.ownerUuid())  // CRITICAL: Preserve owner
                            .shopName(existing.shopName())
                            // Persist the sign's current type; this wrote the stored one back, so a
                            // TYPE change never survived a restart (#2118)
                            .shopType(barterSign.getType() != null
                                    ? barterSign.getType().toShopType(existing.shopType())
                                    : existing.shopType())
                            .signLocation(existing.locationWorld(), existing.locationX(), existing.locationY(), existing.locationZ())
                            .chestLocation(existing.chestLocationWorld(), existing.chestLocationX(), existing.chestLocationY(), existing.chestLocationZ())
                            .isActive(existing.isActive())
                            .createdAt(existing.createdAt())
                            .lastModified(new java.sql.Timestamp(System.currentTimeMillis()));  // Update timestamp

                    // Merge configuration fields from BarterSign (only these change)
                    if (barterSign.getItemOffering() != null) {
                        builder.configuredOffering(barterSign.getItemOffering());
                    }

                    if (barterSign.getPriceItem() != null) {
                        builder.configuredPrice(barterSign.getPriceItem(), barterSign.getPriceAmount());
                    }

                    if (!barterSign.getAcceptedPayments().isEmpty()) {
                        builder.acceptedPayments(barterSign.getAcceptedPayments());
                    }

                    // lockedItemType no longer persisted - multi-type derived from offering + payments

                    if (!barterSign.isStackable() && barterSign.getStoredNonStackMode() != null) {
                        builder.nonStackMode(barterSign.getStoredNonStackMode().name());
                    }
                    builder.isStackable(barterSign.isStackable())
                           .typeDetected(barterSign.isTypeDetected())
                           .isAdminShop(barterSign.isAdmin());

                    ShopDataDTO dto = builder.build();

                    // Save asynchronously. saveConfiguration also deletes config keys absent from
                    // the DTO: upsert-only saving brought a removed payment or price back (#2118)
                    return repository.saveConfiguration(dto)
                            .thenAccept(saved -> {
                                // Listing history: a row only when the offer or the payments changed (#2902)
                                if (plugin.getEconomyCapture() != null) {
                                    plugin.getEconomyCapture().listingSaved(existing, dto, changedBy);
                                }
                                logger.debug("Saved config for shop " + shopId + ": offering=" +
                                        (barterSign.getItemOffering() != null ? barterSign.getItemOffering().getType() : "none") +
                                        ", payments=" + barterSign.getAcceptedPayments().size());
                            });
                })
                .exceptionally(e -> {
                    logger.error("Failed to save shop config for shop " + shopId + ": " + e.getMessage());
                    return null;
                });
    }

    /**
     * Load BarterSign configuration from ShopDataDTO and populate the BarterSign.
     * Called when creating a BarterSign from database data.
     *
     * @param barterSign The BarterSign to populate
     * @param dto The ShopDataDTO containing persisted configuration
     */
    /**
     * A SELL or BUY row as the BARTER row it now is (#2882), or null if it is not SELL/BUY.
     * Only a row with no payment list gets its price as the one payment option; a row that already
     * has payments (every production SELL row, 2027-01-01) keeps them. Pure, so start-up can save
     * the result and a second start-up finds nothing to change.
     */
    public static ShopDataDTO asBarter(ShopDataDTO dto) {
        if (dto == null || !isRetiredType(dto)) return null;
        java.util.Map<String, String> meta = new java.util.HashMap<>(dto.metadata() != null ? dto.metadata() : java.util.Map.of());
        String payments = meta.get("shop_config_accepted_payments");
        if (payments == null || payments.isBlank() || payments.trim().equals("[]")) {
            var price = dto.getConfiguredPriceItem();
            int amount = dto.getConfiguredPriceAmount();
            if (price != null && amount > 0) {
                var payment = price.clone();
                payment.setAmount(amount);
                String json = org.fourz.BarterShops.data.ShopConfigSerializer.serializeItemStackList(java.util.List.of(payment));
                if (json != null) meta.put("shop_config_accepted_payments", json);
            }
        }
        return new ShopDataDTO(dto.shopId(), dto.ownerUuid(), dto.shopName(), ShopDataDTO.ShopType.BARTER,
            dto.locationWorld(), dto.locationX(), dto.locationY(), dto.locationZ(),
            dto.chestLocationWorld(), dto.chestLocationX(), dto.chestLocationY(), dto.chestLocationZ(),
            dto.isActive(), dto.createdAt(), dto.lastModified(), meta, dto.groupId());
    }

    static boolean isRetiredType(ShopDataDTO dto) {
        return dto.shopType() == ShopDataDTO.ShopType.SELL || dto.shopType() == ShopDataDTO.ShopType.BUY;
    }

    public void loadSignConfiguration(BarterSign barterSign, ShopDataDTO dto) {
        // Restore offering
        var offering = dto.getConfiguredOffering();
        if (offering != null) {
            barterSign.configureStackableShop(offering, offering.getAmount());
        }

        // Restore price
        var priceItem = dto.getConfiguredPriceItem();
        int priceAmount = dto.getConfiguredPriceAmount();
        if (priceItem != null && priceAmount > 0) {
            barterSign.configurePrice(priceItem, priceAmount);
        }

        // Restore accepted payments
        var payments = dto.getAcceptedPayments();
        if (!payments.isEmpty()) {
            for (var payment : payments) {
                barterSign.addPaymentOption(payment, payment.getAmount());
            }
        } else if (isRetiredType(dto) && priceItem != null && priceAmount > 0) {
            // #2882: a SELL or BUY row now loads as BARTER. Its price was its only payment, so make
            // it the payment option, else the sign would show "No payment options".
            var payment = priceItem.clone();
            barterSign.addPaymentOption(payment, priceAmount);
            logger.info("Shop " + dto.shopId() + " was " + dto.shopType() + "; now BARTER with its price as payment (#2882)");
        }

        // Restore configuration flags
        barterSign.setStackable(dto.isStackable());
        barterSign.setTypeDetected(dto.isTypeDetected());
        barterSign.setAdmin(dto.isAdminShop());
        // #2845: no stored mode = BIN (non-stacking shops saved before the modes are bins)
        barterSign.setNonStackMode(org.fourz.BarterShops.shop.NonStackMode.parse(dto.getNonStackMode()));

        // lockedItemType no longer loaded - multi-type derived from offering + payments at runtime

        logger.debug("Loaded config for shop " + dto.shopId() +
                ": offering=" + (offering != null ? offering.getType() : "none") +
                ", stackable=" + dto.isStackable() +
                ", typeDetected=" + dto.isTypeDetected());
    }
}
