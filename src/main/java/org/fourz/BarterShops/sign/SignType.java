package org.fourz.BarterShops.sign;

import org.fourz.BarterShops.data.dto.ShopDataDTO.ShopType;

public enum SignType {
    BARTER,
    /** Not offered (#2882: Ravenkraft trading is barter only). Kept so an old value still parses. */
    SELL,
    /** Not offered (#2882). Kept so an old value still parses. */
    BUY;

    /** The types a player can pick. SELL and BUY are never offered (#2882). */
    public static boolean isOffered(SignType t) {
        return t == BARTER;
    }

    /**
     * Sign type for a persisted shop_type. ADMIN is a server-managed row, not a sign mode, so it
     * runs as a BARTER sign (admin behaviour comes from shop_config_is_admin).
     */
    public static SignType fromShopType(ShopType shopType) {
        if (shopType == null) return BARTER;
        // SELL and BUY rows load as BARTER (#2882); ShopConfigManager moves their price into the
        // payment list so the shop still trades
        return switch (shopType) {
            case SELL, BUY, BARTER, ADMIN -> BARTER;
        };
    }

    /**
     * shop_type to persist for this sign type. An ADMIN row keeps ADMIN: cycling the sign
     * must not demote a server-managed shop (#2118).
     */
    public ShopType toShopType(ShopType existing) {
        if (existing == ShopType.ADMIN) return ShopType.ADMIN;
        // Never persist SELL or BUY again (#2882)
        return ShopType.BARTER;
    }
}
