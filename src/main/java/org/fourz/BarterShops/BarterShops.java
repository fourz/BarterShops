package org.fourz.BarterShops;

import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.fourz.BarterShops.command.CommandManager;
import org.fourz.BarterShops.config.ConfigManager;
import org.fourz.BarterShops.config.TypeAvailabilityManager;
import org.fourz.rvnkcore.data.FallbackTracker;
import org.fourz.BarterShops.data.IConnectionProvider;
import org.fourz.BarterShops.data.repository.IShopGroupRepository;
import org.fourz.BarterShops.data.repository.IShopRepository;
import org.fourz.BarterShops.data.repository.impl.ConnectionProviderImpl;
import org.fourz.BarterShops.data.repository.impl.ShopGroupRepositoryImpl;
import org.fourz.BarterShops.data.repository.impl.ShopRepositoryImpl;
import org.fourz.BarterShops.service.IShopGroupService;
import org.fourz.BarterShops.service.impl.ShopGroupServiceImpl;
import org.fourz.BarterShops.economy.EconomyManager;
import org.fourz.BarterShops.economy.ShopFeeCalculator;
import org.fourz.BarterShops.notification.NotificationManager;
import org.fourz.BarterShops.protection.ProtectionManager;
import org.fourz.BarterShops.data.repository.IRatingRepository;
import org.fourz.BarterShops.data.repository.ITradeRepository;
import org.fourz.BarterShops.data.repository.impl.RatingRepositoryImpl;
import org.fourz.BarterShops.data.repository.impl.TradeRepositoryImpl;
import org.fourz.BarterShops.service.IShopService;
import org.fourz.BarterShops.service.IRatingService;
import org.fourz.BarterShops.service.IStatsService;
import org.fourz.BarterShops.service.ITradeService;
import org.fourz.BarterShops.service.ITransactionLogger;
import org.fourz.BarterShops.service.impl.RatingServiceImpl;
import org.fourz.BarterShops.service.impl.StatsServiceImpl;
import org.fourz.BarterShops.service.impl.TradeServiceImpl;
import org.fourz.BarterShops.sign.SignManager;
import org.fourz.BarterShops.container.ContainerManager;
import org.fourz.BarterShops.shop.ShopManager;
import org.fourz.BarterShops.trade.TradeEngine;
import org.fourz.BarterShops.trade.TradeConfirmationGUI;
import org.fourz.BarterShops.template.TemplateManager;
import org.fourz.BarterShops.preferences.ShopPreferenceManager;
import org.fourz.BarterShops.inspection.ShopInfoDisplayHelper;
import org.fourz.BarterShops.data.RetentionManager;
import org.fourz.rvnkcore.util.PlayerLookup;
import org.fourz.rvnkcore.util.log.LogManager;

public class BarterShops extends JavaPlugin {
    private ConfigManager configManager;
    private CommandManager commandManager;
    private SignManager signManager;
    private ContainerManager containerManager;
    private ShopManager shopManager;
    private TradeEngine tradeEngine;
    private TradeConfirmationGUI tradeConfirmationGUI;
    private org.fourz.BarterShops.trade.BinPickerGUI binPickerGUI;  // #2845
    private NotificationManager notificationManager;
    private TemplateManager templateManager;
    private ProtectionManager protectionManager;
    private ShopPreferenceManager preferenceManager;
    private ShopInfoDisplayHelper shopInfoDisplayHelper;
    private org.fourz.BarterShops.trade.AutoExchangeHandler autoExchangeHandler;
    private IRatingService ratingService;
    private IStatsService statsService;
    private EconomyManager economyManager;
    private ShopFeeCalculator feeCalculator;
    private TypeAvailabilityManager typeAvailabilityManager;
    private LogManager logger;
    private PlayerLookup playerLookup;
    private org.fourz.BarterShops.service.IShopOwnershipService ownershipService;

    // Database layer (impl-11)
    private ConnectionProviderImpl connectionProvider;
    private FallbackTracker fallbackTracker;
    private IShopRepository shopRepository;
    private ITradeRepository tradeRepository;
    private TradeServiceImpl tradeService;
    private RetentionManager retentionManager;

    private IShopGroupRepository shopGroupRepository;
    /** Economy data capture (fourz/Ravenkaft-Dev#2902); null when the database layer did not start. */
    private org.fourz.BarterShops.data.repository.impl.EconomyCaptureRepositoryImpl economyCaptureRepository;
    private org.fourz.BarterShops.capture.EconomyCapture economyCapture;
    private IShopGroupService shopGroupService;
    // Periodic co-owner cache reload, so changes made on another server show up (#2118)
    private org.bukkit.scheduler.BukkitTask groupCacheRefreshTask;
    private static final long GROUP_CACHE_REFRESH_TICKS = 60L * 20L;
    private ITransactionLogger transactionLogger;

    // Plugin lifecycle tracking
    private long startTime;

    // RVNKCore integration
    private boolean rvnkCoreAvailable = false;
    private Object rvnkCoreInstance = null;
    private org.fourz.rvnkcore.service.registry.ServiceRegistry rvnkServiceRegistry;
    // shopApiInitializer removed — API routing handled by RVNKCore's BarterShopsController

    @Override
    public void onEnable() {
        this.startTime = System.currentTimeMillis();
        this.logger = LogManager.getInstance(this, "BarterShops");

        // Log version for deployment verification
        logger.info("BarterShops v" + this.getDescription().getVersion() + " - Enabling");

        this.configManager = new ConfigManager(this);
        this.notificationManager = new NotificationManager(this);
        getServer().getPluginManager().registerEvents(
                new org.fourz.BarterShops.notification.PreferenceCacheInvalidationListener(notificationManager), this);
        this.templateManager = new TemplateManager(this);
        this.protectionManager = new ProtectionManager(this);
        this.economyManager = new EconomyManager(this);
        this.feeCalculator = new ShopFeeCalculator(economyManager);
        this.typeAvailabilityManager = new TypeAvailabilityManager(this, configManager, economyManager);
        // #2444: follow the Vault provider across TokenEconomy unload/load instead of caching it.
        if (economyManager.isVaultPresent()) {
            economyManager.setProviderChangeListener(typeAvailabilityManager::loadEnabledTypes);
            getServer().getPluginManager().registerEvents(
                    new org.fourz.BarterShops.economy.EconomyProviderListener(economyManager), this);
        }

        // Initialize database layer BEFORE SignManager (bug-35: SignManager needs shopRepository in constructor)
        initializeDatabaseLayer();

        // Start retention scheduler after DB init (requires tradeRepository)
        if (tradeRepository != null && configManager.isRetentionEnabled()) {
            this.retentionManager = new RetentionManager(this, tradeRepository);
            this.retentionManager.start();
        }

        this.signManager = new SignManager(this);
        this.containerManager = new ContainerManager(this);
        this.shopManager = new ShopManager(this);
        this.tradeEngine = new TradeEngine(this);
        this.tradeConfirmationGUI = new TradeConfirmationGUI(this);
        this.binPickerGUI = new org.fourz.BarterShops.trade.BinPickerGUI(this);

        // Initialize ownership service (centralized shop ownership management)
        this.ownershipService = new org.fourz.BarterShops.service.impl.ShopOwnershipServiceImpl(this);
        logger.debug("Ownership service initialized");

        // Load signs from database now that both signManager and shopRepository are initialized
        if (signManager != null && shopRepository != null) {
            signManager.loadSignsFromDatabase();
        }

        // Economy data capture: prune, item_type backfill and the stock timer (#2902)
        if (economyCapture != null) {
            economyCapture.start();
        }

        // Initialize shop group service (after signManager + repositories)
        initializeShopGroupService();

        // Initialize preference system
        this.preferenceManager = new ShopPreferenceManager(this);
        logger.debug("Preference manager initialized");

        // Initialize auto-exchange handler (after tradeEngine + preferenceManager)
        this.autoExchangeHandler = new org.fourz.BarterShops.trade.AutoExchangeHandler(
            this, tradeEngine, preferenceManager
        );
        logger.debug("Auto-exchange handler initialized");

        // Initialize info display helper
        this.shopInfoDisplayHelper = new ShopInfoDisplayHelper(this, preferenceManager);
        logger.debug("Shop info display helper initialized");

        // Initialize RatingService (requires database layer)
        initializeRatingService();

        // Initialize StatsService (requires ShopService + RatingService)
        initializeStatsService();

        // Initialize PlayerLookup before RVNKCore registration so API endpoints can resolve names.
        // PlayerLookup detects RVNKCore PlayerService lazily, so order with registerWithRVNKCore is safe.
        this.playerLookup = new PlayerLookup(this).enableMojangAPI();

        // Register with RVNKCore ServiceRegistry if available
        registerWithRVNKCore();

        // Pre-load player names from DB (async, non-blocking — runs after RVNKCore services are registered)
        this.playerLookup.preloadFromDatabase();

        // CommandManager after services so conditional subcommands (rate/reviews/stats) register (bug-11)
        this.commandManager = new CommandManager(this);

        // Apply configured log level to all BarterShops instances now that all managers are created.
        // Use setPluginLogLevel (not setGlobalLogLevel) to avoid resetting other plugins' log levels.
        LogManager.setPluginLogLevel(this, configManager.getLogLevel());
        if (!java.util.logging.Level.INFO.equals(configManager.getLogLevel())) {
            logger.info("Log level set to: " + configManager.getLogLevel());
        }

        logger.info("BarterShops has been loaded");
    }

    @Override
    public void onDisable() {
        if (logger == null) {
            getLogger().warning("Logger was null during shutdown");
            return;
        }

        logger.info("BarterShops is shutting down...");

        // Unregister from RVNKCore before cleanup
        unregisterFromRVNKCore();

        try {
            cleanupManagers();
        } catch (RuntimeException e) {
            logger.error("Failed to cleanup managers", e);
        } finally {
            logger.info("BarterShops has been unloaded");
        }
    }

    /**
     * Initializes the database layer (ConnectionProvider, FallbackTracker, ShopRepository).
     */
    private void initializeDatabaseLayer() {
        try {
            this.fallbackTracker = new FallbackTracker(
                    getConfigManager().getInt("database.max-failures", 3),
                    getConfigManager().getLong("database.recovery-time-ms", 30000L),
                    org.fourz.rvnkcore.util.log.LogManager.getInstance(this, "FallbackTracker"));
            this.connectionProvider = new ConnectionProviderImpl(this);
            this.connectionProvider.initialize();
            this.shopRepository = new ShopRepositoryImpl(this, connectionProvider, fallbackTracker);
            this.tradeRepository = new TradeRepositoryImpl(this, connectionProvider, fallbackTracker);
            this.tradeService = new TradeServiceImpl(this, tradeRepository, fallbackTracker);
            this.shopGroupRepository = new ShopGroupRepositoryImpl(this, connectionProvider, fallbackTracker);
            this.economyCaptureRepository = new org.fourz.BarterShops.data.repository.impl
                    .EconomyCaptureRepositoryImpl(this, connectionProvider, fallbackTracker);
            this.economyCapture = new org.fourz.BarterShops.capture.EconomyCapture(this, economyCaptureRepository);

            logger.info("Database layer initialized successfully (" + connectionProvider.getDatabaseType() + ")");
        } catch (Exception e) {
            logger.warning("Failed to initialize database layer: " + e.getMessage());
            logger.warning("Running in fallback mode (in-memory storage)");
            // Fallback: create a fallback tracker in failed state
            if (fallbackTracker != null) {
                fallbackTracker.enterFallbackMode("Database initialization failed: " + e.getMessage());
            }
        }
    }

    /**
     * Initializes the RatingService with its repository dependency.
     */
    private void initializeRatingService() {
        if (connectionProvider == null || fallbackTracker == null) {
            logger.info("RatingService skipped - database layer not available");
            return;
        }
        try {
            IRatingRepository ratingRepo = new RatingRepositoryImpl(this, connectionProvider, fallbackTracker);
            this.ratingService = new RatingServiceImpl(this, ratingRepo, shopRepository);
            logger.debug("RatingService initialized");
        } catch (Exception e) {
            logger.warning("Failed to initialize RatingService: " + e.getMessage());
        }
    }

    /**
     * Initializes the StatsService with ShopService and RatingService dependencies.
     */
    private void initializeStatsService() {
        Object shopServiceObj = createShopService();
        if (shopServiceObj == null) {
            logger.info("StatsService skipped - ShopServiceImpl not available");
            return;
        }
        try {
            this.statsService = new StatsServiceImpl(this, (IShopService) shopServiceObj, ratingService);
            logger.debug("StatsService initialized");
        } catch (Exception e) {
            logger.warning("Failed to initialize StatsService: " + e.getMessage());
        }
    }

    /**
     * Gets the plugin start time in milliseconds since epoch.
     *
     * @return Plugin start timestamp
     */
    public long getStartTime() {
        return startTime;
    }

    /**
     * Checks if RVNKCore integration is available.
     *
     * @return true if RVNKCore services are registered
     */
    public boolean isRVNKCoreAvailable() {
        return rvnkCoreAvailable;
    }

    /**
     * Initializes the ShopGroupService for shop grouping and co-ownership.
     */
    private void initializeShopGroupService() {
        if (shopGroupRepository == null || shopRepository == null) {
            logger.info("ShopGroupService skipped - database layer not available");
            return;
        }
        try {
            this.shopGroupService = new ShopGroupServiceImpl(this, shopGroupRepository, shopRepository);
            logger.debug("ShopGroupService initialized");

            // Run startup migration (async, non-blocking)
            shopGroupService.migrateExistingShops()
                .exceptionally(ex -> {
                    logger.warning("Shop group migration failed: " + ex.getMessage());
                    return null;
                });

            // Co-owner cache: load now (async), then reload every 60 s. Sign clicks read only this
            // cache, never the database (#2118)
            IShopGroupService groupService = shopGroupService;
            groupService.refreshAccessCache();
            groupCacheRefreshTask = getServer().getScheduler().runTaskTimerAsynchronously(this,
                () -> groupService.refreshAccessCache(),
                GROUP_CACHE_REFRESH_TICKS, GROUP_CACHE_REFRESH_TICKS);
        } catch (Exception e) {
            logger.warning("Failed to initialize ShopGroupService: " + e.getMessage());
        }
    }

    /**
     * Registers services with RVNKCore ServiceRegistry if available.
     * Uses reflection to avoid hard dependency on RVNKCore classes.
     */
    private void registerWithRVNKCore() {
        Plugin rvnkCorePlugin = getServer().getPluginManager().getPlugin("RVNKCore");
        if (rvnkCorePlugin == null || !rvnkCorePlugin.isEnabled()) {
            logger.info("RVNKCore not found - running in standalone mode");
            return;
        }

        try {
            // Get RVNKCore instance via static getInstance() method
            Class<?> rvnkCoreClass = Class.forName("org.fourz.rvnkcore.RVNKCore");
            Object coreInstance = rvnkCoreClass.getMethod("getInstance").invoke(null);
            if (coreInstance == null) {
                logger.warning("RVNKCore instance is null - services not registered");
                return;
            }

            // Get the ServiceRegistry from RVNKCore
            Object serviceRegistry = rvnkCoreClass.getMethod("getServiceRegistry").invoke(coreInstance);
            if (serviceRegistry == null) {
                logger.warning("RVNKCore ServiceRegistry is null - services not registered");
                return;
            }

            // Set rvnkServiceRegistry early so createShopService() can pass it to ShopServiceImpl
            rvnkServiceRegistry = (org.fourz.rvnkcore.service.registry.ServiceRegistry) serviceRegistry;

            // Get the registerService method
            Class<?> registryClass = serviceRegistry.getClass();
            java.lang.reflect.Method registerMethod = registryClass.getMethod("registerService", Class.class, Object.class);

            int registered = 0;

            // Register ShopServiceImpl if available
            Object shopService = createShopService();
            if (shopService != null) {
                registerMethod.invoke(serviceRegistry, IShopService.class, shopService);
                registered++;
            } else {
                logger.debug("ShopServiceImpl not available - skipping IShopService registration");
            }

            if (ratingService != null) {
                registerMethod.invoke(serviceRegistry, IRatingService.class, ratingService);
                registered++;
            }

            if (statsService != null) {
                registerMethod.invoke(serviceRegistry, IStatsService.class, statsService);
                registered++;
            }

            if (tradeService != null) {
                registerMethod.invoke(serviceRegistry, ITradeService.class, tradeService);
                registered++;
            }

            // Register IBarterShopsApiService for RVNKCore's BarterShopsController
            Object shopServiceForApi = createShopService();
            org.fourz.BarterShops.api.ShopApiEndpointImpl apiService =
                new org.fourz.BarterShops.api.ShopApiEndpointImpl(
                    shopServiceForApi != null ? (IShopService) shopServiceForApi : null,
                    tradeService,
                    null,  // IShopDatabaseService - impl pending
                    shopGroupService,
                    this.playerLookup
                );
            Class<?> apiServiceInterface = Class.forName("org.fourz.rvnkcore.api.service.IBarterShopsApiService");
            registerMethod.invoke(serviceRegistry, apiServiceInterface, apiService);
            registered++;

            rvnkCoreAvailable = true;
            rvnkCoreInstance = coreInstance;
            logger.info("RVNKCore integration enabled - " + registered + " services registered");

            // Pass ServiceRegistry to TradeEngine for webhook notifications
            if (tradeEngine != null) {
                tradeEngine.setServiceRegistry(rvnkServiceRegistry);
            }

            // Register notification types with PlayerPreferencesService
            registerNotificationTypes();

        } catch (ClassNotFoundException e) {
            logger.info("RVNKCore classes not found - running in standalone mode");
        } catch (NoClassDefFoundError e) {
            // Extract just the class name from the message for clarity
            String missingClass = e.getMessage().replaceAll(".*/", "").replaceAll("\\s.*", "");
            logger.info("Running in standalone mode (missing dependency: " + missingClass + ")");
        } catch (Exception e) {
            logger.warning("Failed to register with RVNKCore: " + e.getMessage());
            logger.warning("Running in standalone mode");
        }
    }

    /**
     * Registers notification types with PlayerPreferencesService so players can control
     * which shop notifications they receive via /pref bartershops.
     */
    private void registerNotificationTypes() {
        try {
            org.fourz.rvnkcore.RVNKCore core = org.fourz.rvnkcore.RVNKCore.getInstance();
            if (core == null) return;

            org.fourz.rvnkcore.service.registry.ServiceRegistry registry = core.getServiceRegistry();
            if (registry == null) return;

            org.fourz.rvnkcore.api.service.PlayerPreferencesService prefsService =
                    registry.getService(org.fourz.rvnkcore.api.service.PlayerPreferencesService.class);
            if (prefsService == null) {
                logger.debug("PlayerPreferencesService not available - notification types not registered");
                return;
            }

            java.util.List<org.fourz.rvnkcore.api.model.NotificationTypeDefinition> types =
                    java.util.Arrays.asList(
                            new org.fourz.rvnkcore.api.model.NotificationTypeDefinition(
                                    "bartershops", "shop_stock_low", "Shop stock running low", true),
                            new org.fourz.rvnkcore.api.model.NotificationTypeDefinition(
                                    "bartershops", "shop_sale", "Shop item sold", true),
                            new org.fourz.rvnkcore.api.model.NotificationTypeDefinition(
                                    "bartershops", "review_received", "Shop review received", true),
                            new org.fourz.rvnkcore.api.model.NotificationTypeDefinition(
                                    "bartershops", "price_change", "Nearby shop price changed", false),
                            new org.fourz.rvnkcore.api.model.NotificationTypeDefinition(
                                    "bartershops", "system", "System and admin announcements", true)
                    );

            prefsService.registerNotificationTypes("bartershops", types);
            logger.debug("Registered " + types.size() + " notification types with PlayerPreferencesService");

        } catch (Exception e) {
            logger.debug("Failed to register notification types: " + e.getMessage());
        }
    }

    /**
     * Creates the ShopServiceImpl instance for RVNKCore registration.
     * Returns null if the implementation is not yet available.
     *
     * @return ShopServiceImpl instance or null
     */
    private Object createShopService() {
        try {
            // Try to instantiate ShopServiceImpl with ServiceRegistry for webhook support
            Class<?> implClass = Class.forName("org.fourz.BarterShops.service.impl.ShopServiceImpl");
            try {
                return implClass.getConstructor(BarterShops.class, IShopRepository.class,
                        org.fourz.rvnkcore.service.registry.ServiceRegistry.class)
                        .newInstance(this, shopRepository, rvnkServiceRegistry);
            } catch (NoSuchMethodException e) {
                // Fall back to 2-arg constructor
                return implClass.getConstructor(BarterShops.class, IShopRepository.class)
                        .newInstance(this, shopRepository);
            }
        } catch (ClassNotFoundException e) {
            logger.debug("ShopServiceImpl not found - impl-11 pending");
            return null;
        } catch (NoSuchMethodException e) {
            // Fall back to plugin-only constructor
            try {
                Class<?> implClass = Class.forName("org.fourz.BarterShops.service.impl.ShopServiceImpl");
                return implClass.getConstructor(BarterShops.class).newInstance(this);
            } catch (Exception ex) {
                logger.warning("Failed to create ShopServiceImpl: " + ex.getMessage());
                return null;
            }
        } catch (Exception e) {
            logger.warning("Failed to create ShopServiceImpl: " + e.getMessage());
            return null;
        }
    }


    /**
     * Unregisters services from RVNKCore ServiceRegistry.
     */
    private void unregisterFromRVNKCore() {
        if (!rvnkCoreAvailable || rvnkCoreInstance == null) {
            return;
        }

        try {
            Class<?> rvnkCoreClass = rvnkCoreInstance.getClass();
            Object serviceRegistry = rvnkCoreClass.getMethod("getServiceRegistry").invoke(rvnkCoreInstance);
            if (serviceRegistry == null) {
                return;
            }

            Class<?> registryClass = serviceRegistry.getClass();
            java.lang.reflect.Method unregisterMethod = registryClass.getMethod("unregisterService", Class.class);

            // Unregister services in reverse order
            try {
                Class<?> apiServiceInterface = Class.forName("org.fourz.rvnkcore.api.service.IBarterShopsApiService");
                unregisterMethod.invoke(serviceRegistry, apiServiceInterface);
            } catch (ClassNotFoundException ignored) {}
            unregisterMethod.invoke(serviceRegistry, IStatsService.class);
            unregisterMethod.invoke(serviceRegistry, IShopService.class);
            unregisterMethod.invoke(serviceRegistry, IRatingService.class);
            unregisterMethod.invoke(serviceRegistry, ITradeService.class);

            logger.info("Services unregistered from RVNKCore");

        } catch (NoClassDefFoundError e) {
            // Soft-dependency classes not available during shutdown - safe to ignore
        } catch (Exception e) {
            logger.warning("Failed to unregister from RVNKCore: " + e.getMessage());
        }

        rvnkCoreAvailable = false;
        rvnkCoreInstance = null;
    }

    private void cleanupManagers() {
        cleanupManager("preferences", () -> {
            if (preferenceManager != null) {
                preferenceManager.save();
                preferenceManager.clearAll();
                preferenceManager = null;
            }
        });

        cleanupManager("notification", () -> {
            if (notificationManager != null) {
                notificationManager.shutdown();
                notificationManager = null;
            }
        });

        cleanupManager("protection", () -> {
            if (protectionManager != null) {
                protectionManager.cleanup();
                protectionManager = null;
            }
        });

        cleanupManager("container", () -> {
            if (containerManager != null) {
                containerManager.cleanup();
                containerManager = null;
            }
        });

        cleanupManager("sign", () -> {
            if (signManager != null) {
                signManager.cleanup();
                signManager = null;
            }
        });

        cleanupManager("command", () -> {
            if (commandManager != null) {
                commandManager.cleanup();
                commandManager = null;
            }
        });

        cleanupManager("config", () -> {
            if (configManager != null) {
                configManager.cleanup();
                configManager = null;
            }
        });

        cleanupManager("shop", () -> {
            if (shopManager != null) {
                shopManager.cleanup();
                shopManager = null;
            }
        });

        cleanupManager("autoExchange", () -> {
            if (autoExchangeHandler != null) {
                autoExchangeHandler.cleanup();
                autoExchangeHandler = null;
            }
        });

        cleanupManager("trade", () -> {
            if (tradeEngine != null) {
                tradeEngine.shutdown();
                tradeEngine = null;
            }
        });

        cleanupManager("tradeGUI", () -> {
            if (binPickerGUI != null) {
                binPickerGUI.shutdown();
                binPickerGUI = null;
            }
            if (tradeConfirmationGUI != null) {
                tradeConfirmationGUI.shutdown();
                tradeConfirmationGUI = null;
            }
        });

        cleanupManager("template", () -> {
            if (templateManager != null) {
                templateManager.cleanup();
                templateManager = null;
            }
        });

        cleanupManager("retention", () -> {
            if (retentionManager != null) {
                retentionManager.stop();
                retentionManager = null;
            }
        });

        cleanupManager("economyCapture", () -> {
            if (economyCapture != null) {
                economyCapture.stop();
                economyCapture = null;
            }
            if (economyCaptureRepository != null) {
                economyCaptureRepository.shutdown();
                economyCaptureRepository = null;
            }
        });

        cleanupManager("tradeService", () -> {
            tradeService = null;
        });

        cleanupManager("tradeRepository", () -> {
            if (tradeRepository != null && tradeRepository instanceof TradeRepositoryImpl) {
                ((TradeRepositoryImpl) tradeRepository).shutdown();
                tradeRepository = null;
            }
        });

        cleanupManager("shopGroupService", () -> {
            if (groupCacheRefreshTask != null) {
                groupCacheRefreshTask.cancel();
                groupCacheRefreshTask = null;
            }
            if (shopGroupService != null) {
                shopGroupService.clearAccessCache();
            }
            shopGroupService = null;
        });

        cleanupManager("shopGroupRepository", () -> {
            if (shopGroupRepository != null && shopGroupRepository instanceof ShopGroupRepositoryImpl) {
                ((ShopGroupRepositoryImpl) shopGroupRepository).shutdown();
                shopGroupRepository = null;
            }
        });

        cleanupManager("shopRepository", () -> {
            if (shopRepository != null && shopRepository instanceof ShopRepositoryImpl) {
                ((ShopRepositoryImpl) shopRepository).shutdown();
                shopRepository = null;
            }
        });

        cleanupManager("connectionProvider", () -> {
            if (connectionProvider != null) {
                connectionProvider.shutdown();
                connectionProvider = null;
            }
        });
    }

    private void cleanupManager(String managerName, Runnable cleanupTask) {
        try {
            logger.debug("Cleaning up " + managerName + " manager...");
            cleanupTask.run();
        } catch (RuntimeException e) {
            logger.error("Failed to cleanup " + managerName + " manager", e);
        }
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public SignManager getSignManager() {
        return signManager;
    }

    public ContainerManager getContainerManager() {
        return containerManager;
    }

    public ShopManager getShopManager() {
        return shopManager;
    }

    public TradeEngine getTradeEngine() {
        return tradeEngine;
    }

    public TradeConfirmationGUI getTradeConfirmationGUI() {
        return tradeConfirmationGUI;
    }

    public org.fourz.BarterShops.trade.BinPickerGUI getBinPickerGUI() {
        return binPickerGUI;
    }

    public NotificationManager getNotificationManager() {
        return notificationManager;
    }

    public TemplateManager getTemplateManager() {
        return templateManager;
    }

    public ProtectionManager getProtectionManager() {
        return protectionManager;
    }

    public ShopPreferenceManager getPreferenceManager() {
        return preferenceManager;
    }

    public org.fourz.BarterShops.trade.AutoExchangeHandler getAutoExchangeHandler() {
        return autoExchangeHandler;
    }

    public ShopInfoDisplayHelper getShopInfoDisplayHelper() {
        return shopInfoDisplayHelper;
    }

    public IRatingService getRatingService() {
        return ratingService;
    }

    public void setRatingService(IRatingService ratingService) {
        this.ratingService = ratingService;
    }

    public IStatsService getStatsService() {
        return statsService;
    }

    public void setStatsService(IStatsService statsService) {
        this.statsService = statsService;
    }

    public IShopRepository getShopRepository() {
        return shopRepository;
    }

    /** Economy data capture (#2902). Null when the database layer did not start: check before use. */
    public org.fourz.BarterShops.capture.EconomyCapture getEconomyCapture() {
        return economyCapture;
    }

    public IConnectionProvider getConnectionProvider() {
        return connectionProvider;
    }

    public FallbackTracker getFallbackTracker() {
        return fallbackTracker;
    }

    public EconomyManager getEconomyManager() {
        return economyManager;
    }

    public ShopFeeCalculator getFeeCalculator() {
        return feeCalculator;
    }

    public TradeServiceImpl getTradeService() {
        return tradeService;
    }

    public ITradeRepository getTradeRepository() {
        return tradeRepository;
    }

    public PlayerLookup getPlayerLookup() {
        return playerLookup;
    }

    public TypeAvailabilityManager getTypeAvailabilityManager() {
        return typeAvailabilityManager;
    }

    /**
     * Gets the shop ownership service for real-time ownership transfers.
     *
     * @return The IShopOwnershipService instance
     */
    public org.fourz.BarterShops.service.IShopOwnershipService getOwnershipService() {
        return ownershipService;
    }

    public ITransactionLogger getTransactionLogger() {
        return transactionLogger;
    }

    public void setTransactionLogger(ITransactionLogger logger) {
        this.transactionLogger = logger;
    }

    public IShopGroupRepository getShopGroupRepository() {
        return shopGroupRepository;
    }

    public IShopGroupService getShopGroupService() {
        return shopGroupService;
    }

    public org.fourz.rvnkcore.service.registry.ServiceRegistry getServiceRegistry() {
        return rvnkServiceRegistry;
    }
}
