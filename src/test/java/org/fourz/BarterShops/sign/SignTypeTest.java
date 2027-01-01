package org.fourz.BarterShops.sign;

import org.fourz.BarterShops.data.dto.ShopDataDTO.ShopType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sign type and shop_type: ADMIN rows stay ADMIN (#2118); trading is barter only (#2882). */
class SignTypeTest {

    @Test
    void barterRoundTrips() {
        assertEquals(SignType.BARTER, SignType.fromShopType(SignType.BARTER.toShopType(ShopType.BARTER)));
    }

    @Test
    void retiredSellAndBuyRowsLoadAsBarter() {
        assertEquals(SignType.BARTER, SignType.fromShopType(ShopType.SELL));
        assertEquals(SignType.BARTER, SignType.fromShopType(ShopType.BUY));
    }

    @Test
    void sellAndBuyAreNeverPersistedAgain() {
        assertEquals(ShopType.BARTER, SignType.SELL.toShopType(ShopType.SELL));
        assertEquals(ShopType.BARTER, SignType.BUY.toShopType(ShopType.BUY));
    }

    @Test
    void onlyBarterIsOffered() {
        assertTrue(SignType.isOffered(SignType.BARTER));
        assertFalse(SignType.isOffered(SignType.SELL));
        assertFalse(SignType.isOffered(SignType.BUY));
    }

    @Test
    void adminRowKeepsAdminAndRunsAsBarter() {
        assertEquals(ShopType.ADMIN, SignType.SELL.toShopType(ShopType.ADMIN));
        assertEquals(SignType.BARTER, SignType.fromShopType(ShopType.ADMIN));
        assertEquals(SignType.BARTER, SignType.fromShopType(null));
    }
}
