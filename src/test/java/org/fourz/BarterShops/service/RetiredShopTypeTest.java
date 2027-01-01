package org.fourz.BarterShops.service;

import org.fourz.BarterShops.data.dto.ShopDataDTO;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #2882: a SELL or BUY row becomes the BARTER row it now is. Shaped like production shop 29
 * (2027-01-01): offering, price amount 2, and a payment list already filled.
 */
class RetiredShopTypeTest {

    static final String PAYMENTS = "[{\"type\":\"DIAMOND\",\"amount\":2,\"meta\":{}}]";

    static ShopDataDTO row(ShopDataDTO.ShopType type, Map<String, String> meta) {
        return ShopDataDTO.builder()
            .shopId(29)
            .ownerUuid(UUID.fromString("94c37976-5134-40b0-9e03-722ae6664fea"))
            .shopName("Honeycomb")
            .shopType(type)
            .signLocation("wyoming", 10.0, 64.0, 20.0)
            .chestLocation("wyoming", 10.0, 63.0, 20.0)
            .isActive(true)
            .createdAt(Timestamp.valueOf("2026-12-10 12:00:00"))
            .lastModified(Timestamp.valueOf("2026-12-10 12:00:00"))
            .metadata(meta)
            .groupId(12)
            .build();
    }

    static Map<String, String> prodLikeMeta() {
        Map<String, String> m = new HashMap<>();
        m.put("shop_config_offering", "{\"type\":\"HONEYCOMB\",\"amount\":1,\"meta\":{}}");
        m.put("shop_config_price_item", "{\"type\":\"DIAMOND\",\"amount\":1,\"meta\":{}}");
        m.put("shop_config_price_amount", "2");
        m.put("shop_config_accepted_payments", PAYMENTS);
        return m;
    }

    @Test
    void sellRowWithPaymentsBecomesBarterAndKeepsEverythingElse() {
        ShopDataDTO sell = row(ShopDataDTO.ShopType.SELL, prodLikeMeta());
        ShopDataDTO barter = ShopConfigManager.asBarter(sell);
        assertNotNull(barter);
        assertEquals(ShopDataDTO.ShopType.BARTER, barter.shopType());
        assertEquals(PAYMENTS, barter.metadata().get("shop_config_accepted_payments"), "payments kept as they were");
        assertEquals(sell.metadata(), barter.metadata(), "no other metadata changes");
        assertEquals(29, barter.shopId());
        assertEquals(sell.ownerUuid(), barter.ownerUuid());
        assertEquals("wyoming", barter.locationWorld());
        assertEquals(Integer.valueOf(12), barter.groupId());
        assertTrue(barter.isActive());
    }

    @Test
    void buyRowAlsoBecomesBarter() {
        ShopDataDTO barter = ShopConfigManager.asBarter(row(ShopDataDTO.ShopType.BUY, prodLikeMeta()));
        assertEquals(ShopDataDTO.ShopType.BARTER, barter.shopType());
    }

    @Test
    void barterAndAdminRowsAreLeftAloneSoASecondStartUpChangesNothing() {
        assertNull(ShopConfigManager.asBarter(row(ShopDataDTO.ShopType.BARTER, prodLikeMeta())));
        assertNull(ShopConfigManager.asBarter(row(ShopDataDTO.ShopType.ADMIN, prodLikeMeta())));
        ShopDataDTO once = ShopConfigManager.asBarter(row(ShopDataDTO.ShopType.SELL, prodLikeMeta()));
        assertNull(ShopConfigManager.asBarter(once), "already BARTER: nothing to save again");
        assertNull(ShopConfigManager.asBarter(null));
    }
}
