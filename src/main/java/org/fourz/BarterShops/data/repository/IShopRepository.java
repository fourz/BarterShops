package org.fourz.BarterShops.data.repository;

import org.fourz.BarterShops.data.dto.ShopDataDTO;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Repository interface for shop data access.
 * Follows the Repository pattern for data access abstraction.
 *
 * <p>All methods return CompletableFuture for async database operations.</p>
 * <p>Implementations should use FallbackTracker for graceful degradation.</p>
 */
public interface IShopRepository {

    // ========================================================
    // Shop CRUD Operations
    // ========================================================

    /**
     * Saves a new shop or updates an existing one.
     *
     * @param shop The shop data to save
     * @return CompletableFuture containing the saved shop with generated ID
     */
    CompletableFuture<ShopDataDTO> save(ShopDataDTO shop);

    /**
     * Updates an existing shop's row and its sign configuration in one transaction.
     * Unlike {@link #save}, any {@link ShopDataDTO#CONFIG_METADATA_KEYS} key missing from the
     * DTO is deleted, so removed configuration does not come back on restart. Metadata outside
     * that set is left untouched.
     *
     * @param shop The shop data to save (shopId must be set)
     * @return CompletableFuture containing the saved shop
     */
    CompletableFuture<ShopDataDTO> saveConfiguration(ShopDataDTO shop);

    /**
     * Changes a shop's owner and group in a single UPDATE, so the two can never disagree.
     * An ownership transfer used to save the owner and then ungroup in a second call whose
     * failure was ignored, leaving the old owner's co-owners in control after a restart (#2285).
     *
     * <p>The row changes only while it still has {@code expectedOwner}, so a concurrent transfer
     * is not overwritten and a compensating call made after a failed transfer is a no-op.</p>
     *
     * @param shopId        The shop to change
     * @param expectedOwner The owner the row must have now
     * @param newOwner      The owner to write
     * @param groupId       The group to write, or {@code null} to ungroup the shop
     * @return CompletableFuture with true if the row changed; false in fallback mode, on a SQL
     *         failure, or when the shop is missing or no longer owned by {@code expectedOwner}
     */
    CompletableFuture<Boolean> updateOwnerAndGroup(int shopId, UUID expectedOwner, UUID newOwner,
                                                   Integer groupId);

    /**
     * Finds a shop by its unique ID.
     *
     * @param shopId The shop ID to find
     * @return CompletableFuture containing the shop, or empty if not found
     */
    CompletableFuture<Optional<ShopDataDTO>> findById(int shopId);

    /**
     * Finds a shop by its string identifier.
     *
     * @param shopIdString The shop ID as string
     * @return CompletableFuture containing the shop, or empty if not found
     */
    default CompletableFuture<Optional<ShopDataDTO>> findById(String shopIdString) {
        try {
            return findById(Integer.parseInt(shopIdString));
        } catch (NumberFormatException e) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    /**
     * Deletes a shop by its ID.
     *
     * @param shopId The shop ID to delete
     * @return CompletableFuture with true if deleted, false if not found
     */
    CompletableFuture<Boolean> deleteById(int shopId);

    /**
     * Deactivates a shop by setting is_active = false.
     * Used for orphan cleanup — preserves the record for audit.
     *
     * @param shopId The shop ID to deactivate
     * @return CompletableFuture with true if deactivated
     */
    CompletableFuture<Boolean> deactivate(int shopId);

    /**
     * Checks if a shop exists.
     *
     * @param shopId The shop ID to check
     * @return CompletableFuture with true if exists
     */
    CompletableFuture<Boolean> existsById(int shopId);

    // ========================================================
    // Shop Queries
    // ========================================================

    /**
     * Finds all shops owned by a player.
     *
     * @param ownerUuid The owner's UUID
     * @return CompletableFuture containing list of owned shops
     */
    CompletableFuture<List<ShopDataDTO>> findByOwner(UUID ownerUuid);

    /**
     * Finds a shop at a specific sign location.
     *
     * @param world The world name
     * @param x X coordinate
     * @param y Y coordinate
     * @param z Z coordinate
     * @return CompletableFuture containing the shop, or empty if not found
     */
    CompletableFuture<Optional<ShopDataDTO>> findBySignLocation(
            String world, double x, double y, double z);

    /**
     * Finds shops within a radius of a location.
     *
     * @param world The world name
     * @param x Center X coordinate
     * @param y Center Y coordinate
     * @param z Center Z coordinate
     * @param radius The search radius in blocks
     * @return CompletableFuture containing list of nearby shops
     */
    CompletableFuture<List<ShopDataDTO>> findNearby(
            String world, double x, double y, double z, double radius);

    /**
     * Finds all active shops in a specific world.
     * Used for runtime world hydration (e.g. /world load mid-session).
     *
     * @param worldName The world name to query
     * @return CompletableFuture containing list of active shops in that world
     */
    CompletableFuture<List<ShopDataDTO>> findByWorld(String worldName);

    /**
     * Finds all active shops.
     *
     * @return CompletableFuture containing list of all active shops
     */
    CompletableFuture<List<ShopDataDTO>> findAllActive();

    /**
     * Finds all active shops, and fails instead of answering an empty list when the database cannot
     * be read (fallback mode or an SQL error). For callers that replace a cache with the result, such
     * as {@code /shop reload}: an empty answer from a failed read must not look like "no shops"
     * (fourz/Ravenkaft-Dev#2119).
     *
     * @return the active shops; completes exceptionally when the read failed
     */
    CompletableFuture<List<ShopDataDTO>> findAllActiveOrFail();

    /**
     * Finds all shops (including inactive).
     *
     * @return CompletableFuture containing list of all shops
     */
    CompletableFuture<List<ShopDataDTO>> findAll();

    // ========================================================
    // Statistics
    // ========================================================

    /**
     * Gets the total count of shops.
     *
     * @return CompletableFuture containing the shop count
     */
    CompletableFuture<Integer> count();

    /**
     * Gets the count of shops owned by a player.
     *
     * @param ownerUuid The owner's UUID
     * @return CompletableFuture containing the owner's shop count
     */
    CompletableFuture<Integer> countByOwner(UUID ownerUuid);

    // ========================================================
    // Metadata Operations
    // ========================================================

    /**
     * Gets metadata value for a shop.
     *
     * @param shopId The shop ID
     * @param key The metadata key
     * @return CompletableFuture containing the value, or empty if not found
     */
    CompletableFuture<Optional<String>> getMetadata(int shopId, String key);

    /**
     * Sets metadata value for a shop.
     *
     * @param shopId The shop ID
     * @param key The metadata key
     * @param value The metadata value
     * @return CompletableFuture with true if saved
     */
    CompletableFuture<Boolean> setMetadata(int shopId, String key, String value);

    /**
     * Removes metadata from a shop.
     *
     * @param shopId The shop ID
     * @param key The metadata key to remove
     * @return CompletableFuture with true if removed
     */
    CompletableFuture<Boolean> removeMetadata(int shopId, String key);
}
