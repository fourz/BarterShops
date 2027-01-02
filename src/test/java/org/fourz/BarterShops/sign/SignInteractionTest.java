package org.fourz.BarterShops.sign;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitScheduler;
import org.fourz.BarterShops.BarterShops;
import org.fourz.BarterShops.config.ConfigManager;
import org.fourz.BarterShops.shop.ShopMode;
import org.fourz.BarterShops.service.ITradeService.TradeResultDTO;
import org.fourz.BarterShops.trade.TradeConfirmationGUI;
import org.fourz.BarterShops.trade.TradeEngine;
import org.fourz.BarterShops.trade.TradeSession;
import org.fourz.rvnkcore.util.log.LogManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for SignInteraction.
 * Tests owner configuration interactions and customer trade interactions.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("SignInteraction Tests")
class SignInteractionTest {

    @Mock
    private BarterShops plugin;

    @Mock
    private Server server;

    @Mock
    private BukkitScheduler scheduler;

    @Mock
    private LogManager logger;

    @Mock
    private TradeEngine tradeEngine;

    @Mock
    private TradeConfirmationGUI confirmationGUI;

    @Mock
    private Player owner;

    @Mock
    private Player customer;

    @Mock
    private Sign sign;

    @Mock
    private Container container;

    @Mock
    private Inventory inventory;

    @Mock
    private PlayerInventory playerInventory;

    @Mock
    private PlayerInteractEvent interactEvent;

    @Mock
    private ConfigManager configManager;

    @Mock
    private TradeSession tradeSession;

    private SignInteraction signInteraction;
    private BarterSign barterSign;
    private UUID ownerUuid;
    private UUID customerUuid;

    /**
     * Builds an ItemStack whose max stack size is answered without touching org.bukkit.Registry.
     *
     * ItemStack.getMaxStackSize() resolves through Material.asItemType() into Registry, which is
     * populated by a running server and throws ExceptionInInitializerError in a plain unit test.
     * Spying the stack keeps every other ItemStack behaviour real (clone, type, amount) and only
     * stubs the one lookup that needs a server. See #1954.
     */
    private static ItemStack stackWithSize(Material material, int amount, int maxStackSize) {
        ItemStack stack = spy(new ItemStack(material, amount));
        doReturn(maxStackSize).when(stack).getMaxStackSize();
        return stack;
    }

    @BeforeEach
    void setUp() {
        ownerUuid = UUID.randomUUID();
        customerUuid = UUID.randomUUID();

        // Setup plugin mocks
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(plugin.getTradeEngine()).thenReturn(tradeEngine);
        when(plugin.getTradeConfirmationGUI()).thenReturn(confirmationGUI);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(configManager.getInt(anyString(), anyInt())).thenAnswer(inv -> inv.getArgument(1));
        when(configManager.getLong(anyString(), anyLong())).thenAnswer(inv -> inv.getArgument(1));

        // Setup TypeAvailabilityManager mock
        var typeAvailabilityManager = mock(org.fourz.BarterShops.config.TypeAvailabilityManager.class);
        when(plugin.getTypeAvailabilityManager()).thenReturn(typeAvailabilityManager);
        // Default: cycle through types (BARTER -> SELL -> BUY -> BARTER)
        when(typeAvailabilityManager.getNextSignType(any())).thenAnswer(inv -> {
            SignType current = inv.getArgument(0);
            return switch(current) {
                case BARTER -> SignType.SELL;
                case SELL -> SignType.BUY;
                case BUY -> SignType.BARTER;
            };
        });

        // Setup players
        when(owner.getUniqueId()).thenReturn(ownerUuid);
        when(owner.getName()).thenReturn("ShopOwner");
        when(owner.getInventory()).thenReturn(playerInventory);

        when(customer.getUniqueId()).thenReturn(customerUuid);
        when(customer.getName()).thenReturn("Customer");
        when(customer.getInventory()).thenReturn(playerInventory);

        // Setup container
        when(container.getInventory()).thenReturn(inventory);

        // Setup barter sign
        barterSign = new BarterSign.Builder()
            .id(UUID.randomUUID().toString())
            .owner(ownerUuid)
            .container(container)
            .mode(ShopMode.SETUP)
            .type(SignType.BARTER)
            .signSideDisplayFront(mock(org.bukkit.block.sign.SignSide.class))
            .signSideDisplayBack(mock(org.bukkit.block.sign.SignSide.class))
            .build();

        // Initialize SignInteraction with LogManager mock
        try (MockedStatic<LogManager> logManagerStatic = mockStatic(LogManager.class)) {
            logManagerStatic.when(() -> LogManager.getInstance(any(), anyString())).thenReturn(logger);
            signInteraction = new SignInteraction(plugin);
        }
    }

    // ====== Owner Left Click Tests ======

    @Nested
    @DisplayName("Owner Left Click")
    class OwnerLeftClickTests {

        @Test
        @DisplayName("Owner left click in BOARD mode handles quantity adjustment")
        void handleLeftClick_owner_boardMode() {
            when(owner.hasPermission("bartershops.create")).thenReturn(true);
            barterSign.setMode(ShopMode.BOARD);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleLeftClick(owner, sign, barterSign, interactEvent);

                // BOARD mode left-click delegates to owner board click handler, stays in BOARD
                assertEquals(ShopMode.BOARD, barterSign.getMode());
                verify(interactEvent).setCancelled(true);
            }
        }

        @Test
        @DisplayName("Non-owner left click does nothing")
        void handleLeftClick_notOwner_doesNothing() {
            when(customer.hasPermission("bartershops.create")).thenReturn(true);
            barterSign.setMode(ShopMode.BOARD);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleLeftClick(customer, sign, barterSign, interactEvent);

                assertEquals(ShopMode.BOARD, barterSign.getMode());
                verify(customer, never()).sendMessage(anyString());
                verify(interactEvent, never()).setCancelled(anyBoolean());
                signDisplayStatic.verify(() -> SignDisplay.updateSign(sign, barterSign), never());
            }
        }
    }

    // ====== Owner Right Click Tests ======

    @Nested
    @DisplayName("Owner Right Click")
    class OwnerRightClickTests {

        @Test
        @DisplayName("Owner right click from SETUP advances to TYPE")
        void handleRightClick_ownerFromSetup_advancesToType() {
            barterSign.setMode(ShopMode.SETUP);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleRightClick(owner, sign, barterSign);

                assertEquals(ShopMode.TYPE, barterSign.getMode());
                signDisplayStatic.verify(() -> SignDisplay.updateSign(eq(sign), eq(barterSign), anyBoolean()));
            }
        }

        @Test
        @DisplayName("Owner right click from TYPE advances to DELETE")
        void handleRightClick_ownerFromType_advancesToDelete() {
            barterSign.setMode(ShopMode.TYPE);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleRightClick(owner, sign, barterSign);

                assertEquals(ShopMode.DELETE, barterSign.getMode());
                signDisplayStatic.verify(() -> SignDisplay.updateSign(eq(sign), eq(barterSign), anyBoolean()));
            }
        }

        @Test
        @DisplayName("Owner right click from BOARD advances to SETUP")
        void handleRightClick_ownerFromBoard_advancesToSetup() {
            barterSign.setMode(ShopMode.BOARD);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleRightClick(owner, sign, barterSign);

                assertEquals(ShopMode.SETUP, barterSign.getMode());
                signDisplayStatic.verify(() -> SignDisplay.updateSign(eq(sign), eq(barterSign), anyBoolean()));
            }
        }

        @Test
        @DisplayName("Owner right click from DELETE wraps to BOARD")
        void handleRightClick_ownerFromDelete_wrapsToBoard() {
            barterSign.setMode(ShopMode.DELETE);

            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleRightClick(owner, sign, barterSign);

                assertEquals(ShopMode.BOARD, barterSign.getMode());
                // BOARD mode doesn't schedule revert, so no SignDisplay verify needed
            }
        }
    }

    // ====== Customer Right Click Tests ======

    @Nested
    @DisplayName("Customer Right Click")
    class CustomerRightClickTests {

        private org.bukkit.block.sign.SignSide mockFrontSide;

        @BeforeEach
        void setUpTrade() {
            barterSign.setMode(ShopMode.BOARD);
            when(tradeEngine.isInFallbackMode()).thenReturn(false);

            // Setup sign mock to return proper SignSide
            mockFrontSide = mock(org.bukkit.block.sign.SignSide.class);
            when(sign.getSide(org.bukkit.block.sign.Side.FRONT)).thenReturn(mockFrontSide);

            // Setup shop inventory with stackable offering configured
            ItemStack shopItem = stackWithSize(Material.DIAMOND, 5, 64);
            ItemStack[] contents = new ItemStack[]{shopItem, null, null};
            when(inventory.getContents()).thenReturn(contents);

            // Configure barterSign with stackable offering and price
            barterSign.configureStackableShop(shopItem, 1);
            barterSign.configurePrice(new ItemStack(Material.EMERALD, 1), 1);

            // Setup player inventory
            ItemStack paymentItem = new ItemStack(Material.EMERALD, 1);
            when(playerInventory.getItemInMainHand()).thenReturn(paymentItem);
            when(playerInventory.getContents()).thenReturn(new ItemStack[]{paymentItem});

            // Setup trade session
            when(tradeEngine.initiateTrade(customer, barterSign)).thenReturn(Optional.of(tradeSession));
            when(tradeSession.getSessionId()).thenReturn(UUID.randomUUID().toString());

            // Setup trade execution
            TradeResultDTO successResult = TradeResultDTO.success("tx-123");
            when(tradeEngine.executeTrade(anyString())).thenReturn(CompletableFuture.completedFuture(successResult));
        }

        @Test
        @DisplayName("Customer right click on single-payment BARTER does nothing (trade is left-click)")
        void handleRightClick_customer_singlePayment_doesNothing() {
            when(customer.hasPermission("bartershops.use")).thenReturn(true);

            signInteraction.handleRightClick(customer, sign, barterSign);

            // Single-payment BARTER: right-click does nothing — purchase is left-click only
            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Customer blocked when shop not in BOARD mode")
        void handleRightClick_notBoardMode_blocked() {
            barterSign.setMode(ShopMode.SETUP);

            signInteraction.handleRightClick(customer, sign, barterSign);

            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Customer blocked when trade engine in fallback mode")
        void handleRightClick_fallbackMode_blocked() {
            when(tradeEngine.isInFallbackMode()).thenReturn(true);

            signInteraction.handleRightClick(customer, sign, barterSign);

            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Customer blocked when shop out of stock")
        void handleRightClick_outOfStock_blocked() {
            // Override inventory to be empty
            ItemStack[] emptyContents = new ItemStack[]{null, null, null};
            when(inventory.getContents()).thenReturn(emptyContents);

            signInteraction.handleRightClick(customer, sign, barterSign);

            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Customer blocked when not holding payment item")
        void handleRightClick_noPaymentItem_blocked() {
            // Override with empty inventory
            when(playerInventory.getContents()).thenReturn(new ItemStack[]{new ItemStack(Material.AIR)});

            signInteraction.handleRightClick(customer, sign, barterSign);

            // Trade should not initiate due to insufficient payment
            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Customer blocked when no container configured")
        void handleRightClick_noContainer_blocked() {
            barterSign = new BarterSign.Builder()
                .id(UUID.randomUUID().toString())
                .owner(ownerUuid)
                .container(null)
                .shopContainer(null)
                .mode(ShopMode.BOARD)
                .type(SignType.BARTER)
                .signSideDisplayFront(mockFrontSide)
                .signSideDisplayBack(mock(org.bukkit.block.sign.SignSide.class))
                .build();

            signInteraction.handleRightClick(customer, sign, barterSign);

            // Trade should not initiate due to no container
            verify(tradeEngine, never()).initiateTrade(any(), any());
        }
    }

    // ====== Permission Tests ======

    @Nested
    @DisplayName("Permission Tests")
    class PermissionTests {

        @Test
        @DisplayName("Left click without create permission is blocked")
        void handleRightClick_noPermission_blocked() {
            when(owner.hasPermission("bartershops.create")).thenReturn(false);

            signInteraction.handleLeftClick(owner, sign, barterSign, interactEvent);

            verify(interactEvent, never()).setCancelled(anyBoolean());
            verify(owner, never()).sendMessage(anyString());
        }
    }

    // ====== Economy capture of refusals before the trade engine (fourz/Ravenkaft-Dev#2902) ======

    @Nested
    @DisplayName("Economy capture: non-stackable refusals")
    class CaptureNonStackableTests {

        private org.fourz.BarterShops.capture.EconomyCapture capture;
        private ItemStack sword;

        @BeforeEach
        void setUpShop() {
            capture = mock(org.fourz.BarterShops.capture.EconomyCapture.class);
            when(plugin.getEconomyCapture()).thenReturn(capture);
            when(tradeEngine.isInFallbackMode()).thenReturn(false);
            when(sign.getSide(org.bukkit.block.sign.Side.FRONT)).thenReturn(mock(org.bukkit.block.sign.SignSide.class));
            when(customer.hasPermission("bartershops.use")).thenReturn(true);
            // BarterSign.isCustomer: only a survival player is a customer.
            when(customer.getGameMode()).thenReturn(org.bukkit.GameMode.SURVIVAL);

            sword = stackWithSize(Material.DIAMOND_SWORD, 1, 1);
            barterSign = new BarterSign.Builder()
                .id(UUID.randomUUID().toString())
                .owner(ownerUuid)
                .container(container)
                .mode(ShopMode.BOARD)
                .type(SignType.SELL)
                .signLocation(new org.bukkit.Location(null, 10, 64, 10))
                .signSideDisplayFront(mock(org.bukkit.block.sign.SignSide.class))
                .signSideDisplayBack(mock(org.bukkit.block.sign.SignSide.class))
                .build();
            barterSign.setShopId(7);
            barterSign.configureStackableShop(sword, 1);
            barterSign.setStackable(false);
            barterSign.configurePrice(new ItemStack(Material.EMERALD, 1), 2);

            // The chest is empty; the customer holds the payment.
            when(inventory.getContents()).thenReturn(new ItemStack[]{null, null, null});
            ItemStack payment = payment(5);
            when(interactEvent.getItem()).thenReturn(payment);
            when(playerInventory.getItemInMainHand()).thenReturn(payment);
            when(playerInventory.getContents()).thenReturn(new ItemStack[]{payment});
        }

        /**
         * Emeralds in the customer's inventory. ItemStack.isSimilar reads the item factory of a running
         * server, so the stack answers it here: it is the payment.
         */
        private ItemStack payment(int amount) {
            ItemStack stack = spy(new ItemStack(Material.EMERALD, amount));
            doReturn(true).when(stack).isSimilar(any());
            return stack;
        }

        @Test
        @DisplayName("Exact mode, item not in the chest: OUT_OF_STOCK with the set item")
        void exactShop_empty_recordsOutOfStockWithTheItem() {
            barterSign.setNonStackMode(org.fourz.BarterShops.shop.NonStackMode.EXACT);
            assertTrue(barterSign.isExactShop());

            signInteraction.handleLeftClick(customer, sign, barterSign, interactEvent);

            verify(capture).attempt(eq(7), eq(customerUuid), same(barterSign.getItemOffering()),
                eq(org.fourz.BarterShops.trade.TradeFailureText.Reason.OUT_OF_STOCK));
            verify(tradeEngine, never()).initiateTrade(any(), any());
        }

        @Test
        @DisplayName("Bin mode, empty chest: OUT_OF_STOCK with no item")
        void binShop_empty_recordsOutOfStockWithNoItem() {
            barterSign.setNonStackMode(org.fourz.BarterShops.shop.NonStackMode.BIN);
            assertTrue(barterSign.isBinShop());

            signInteraction.handleLeftClick(customer, sign, barterSign, interactEvent);

            verify(capture).attempt(eq(7), eq(customerUuid), isNull(),
                eq(org.fourz.BarterShops.trade.TradeFailureText.Reason.OUT_OF_STOCK));
        }

        @Test
        @DisplayName("Customer without the payment: NO_PAYMENT, and no OUT_OF_STOCK")
        void customerWithoutPayment_recordsNoPayment() {
            barterSign.setNonStackMode(org.fourz.BarterShops.shop.NonStackMode.EXACT);
            ItemStack one = payment(1);
            when(interactEvent.getItem()).thenReturn(one);
            when(playerInventory.getItemInMainHand()).thenReturn(one);
            when(playerInventory.getContents()).thenReturn(new ItemStack[]{one});

            // The "Need: 2 Emerald" sign text formats an item name, which reads the server's item factory.
            try (MockedStatic<SignDisplay> signDisplayStatic = mockStatic(SignDisplay.class)) {
                signInteraction.handleLeftClick(customer, sign, barterSign, interactEvent);
            }

            verify(capture).attempt(eq(7), eq(customerUuid), same(barterSign.getItemOffering()),
                eq(org.fourz.BarterShops.trade.TradeFailureText.Reason.NO_PAYMENT));
            verify(capture, never()).attempt(anyInt(), any(), any(),
                eq(org.fourz.BarterShops.trade.TradeFailureText.Reason.OUT_OF_STOCK));
        }
    }
}
