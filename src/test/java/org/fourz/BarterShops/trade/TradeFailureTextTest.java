package org.fourz.BarterShops.trade;

import org.fourz.BarterShops.data.Dialects;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** #2822 sign and chat text for failed trades; #2821 UTC "now" per dialect. */
class TradeFailureTextTest {

    private static final String FULL = "Trade failed and rolled back: Shop inventory full - cannot accept payment";

    @Test
    void fullShopGetsShortSignLinesAndAClearChatLine() {
        assertEquals(TradeFailureText.Reason.SHOP_FULL, TradeFailureText.reason(FULL));
        assertArrayEquals(new String[] {"Shop is", "full"}, TradeFailureText.signLines(FULL));
        String chat = TradeFailureText.chatLine(FULL);
        assertTrue(chat.contains("chest is full"), chat);
        assertFalse(chat.contains("rolled back"), "the engine prefix is not shown to players");
    }

    @Test
    void weBuyFullChestNamesTheItemBeingSold() {
        assertTrue(TradeFailureText.chatLine(FULL, true).contains("the item you are selling"));
        assertTrue(TradeFailureText.chatLine(FULL, false).contains("cannot take your payment"));
    }

    @Test
    void everySignLineFitsTheSign() {
        String[] messages = {FULL, "Trade failed and rolled back: Shop out of stock", "Trade failed and rolled back: Insufficient payment",
                "Trade failed and rolled back: Failed to take payment from buyer", "Cannot trade with own shop",
                "Internal error: boom", "Buyer inventory full", null, ""};
        for (String m : messages) {
            for (String line : TradeFailureText.signLines(m)) {
                assertTrue(line.length() <= 15, "sign line too long for '" + m + "': " + line);
            }
            assertNotNull(TradeFailureText.chatLine(m));
        }
    }

    @Test
    void reasonsAreRecognised() {
        assertEquals(TradeFailureText.Reason.OUT_OF_STOCK, TradeFailureText.reason("Trade failed and rolled back: Shop out of stock"));
        assertEquals(TradeFailureText.Reason.NO_PAYMENT, TradeFailureText.reason("Trade failed and rolled back: Insufficient payment"));
        assertEquals(TradeFailureText.Reason.OWN_SHOP, TradeFailureText.reason("Cannot trade with own shop"));
        assertEquals(TradeFailureText.Reason.OTHER, TradeFailureText.reason("Internal error: boom"));
        assertEquals("Trade failed: Internal error: boom", TradeFailureText.chatLine("Trade failed: Internal error: boom"));
    }

    @Test
    void nowUtcPerDialect() {
        assertEquals("UTC_TIMESTAMP()", Dialects.nowUtc("MySQL"));
        assertEquals("UTC_TIMESTAMP()", Dialects.nowUtc("mariadb"));
        assertEquals("CURRENT_TIMESTAMP", Dialects.nowUtc("sqlite"));
        assertEquals("CURRENT_TIMESTAMP", Dialects.nowUtc(null));
    }
}
