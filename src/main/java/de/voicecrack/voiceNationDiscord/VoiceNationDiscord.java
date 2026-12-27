package de.voicecrack.voiceNationDiscord;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.voicecrack.voiceNationDiscord.commands.DiscordCommand;
import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.discord.BotManager;
import de.voicecrack.voiceNationDiscord.discord.ChatListener;
import de.voicecrack.voiceNationDiscord.discord.DiscordAuditLogListener;
import de.voicecrack.voiceNationDiscord.discord.ReportReviewListener;
import de.voicecrack.voiceNationDiscord.luckperms.RankSyncManager;
import de.voicecrack.voiceNationDiscord.utils.CodeCacheManager;
import de.voicecrack.voiceNationCore.api.AuditLogListener;
import de.voicecrack.voiceNationCore.api.BanEvasionAlertListener;
import de.voicecrack.voiceNationCore.api.VoiceNationCoreAPI;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

@Plugin(
        id = "voicenation-discord",
        name = "VoiceNation Discord",
        version = "1.3.0",
        dependencies = {
                @Dependency(id = "luckperms"),
                @Dependency(id = "voicenation-core", optional = true),
                @Dependency(id = "carbonchat", optional = true)
        }
)
public final class VoiceNationDiscord {
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    private Database database;
    private BotManager botManager;
    private RankSyncManager rankSyncManager;
    private AutoCloseable carbonChatBridge;
    private EventSubscription<UserDataRecalculateEvent> luckPermsSubscription;
    private ScheduledTask cleanupTask;
    private VoiceNationCoreAPI voiceNationCoreAPI;
    private ReportReviewListener reportReviewListener;
    private VoiceNationCoreAPI auditLogCoreAPI;
    private AuditLogListener auditLogListener;
    private VoiceNationCoreAPI banEvasionCoreAPI;
    private BanEvasionAlertListener banEvasionAlertListener;

    @Inject
    public VoiceNationDiscord(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        try {
            PluginConfig config = PluginConfig.load(dataDirectory);
            boolean reportChannelConfigured = config.reportChannelId().matches("\\d+");
            logger.info("Discord report channel configured: {}.",
                    reportChannelConfigured ? "yes" : "no");
            database = new Database(dataDirectory.resolve("linked-accounts.sqlite"));
            CodeCacheManager codeCache = new CodeCacheManager();
            botManager = new BotManager(config, logger);
            LuckPerms luckPerms = LuckPermsProvider.get();
            rankSyncManager = new RankSyncManager(config, database, botManager, luckPerms, logger);

            botManager.start(database, codeCache, rankSyncManager, server, luckPerms);
            boolean reportListenerActive = false;
            VoiceNationCoreAPI coreAPI = null;
            ReportReviewListener listener = null;
            try {
                if (server.getPluginManager().isLoaded("voicenation-core")) {
                    coreAPI = VoiceNationCoreAPI.get();
                    if (coreAPI == null) {
                        throw new IllegalStateException("VoiceNation-Core API is not initialized");
                    }
                    listener = new ReportReviewListener(config, botManager, logger);
                    coreAPI.registerReportListener(listener);
                    botManager.addEventListener(listener);
                    voiceNationCoreAPI = coreAPI;
                    reportReviewListener = listener;
                    reportListenerActive = true;
                }
            } catch (Throwable throwable) {
                if (coreAPI != null && listener != null) {
                    try {
                        coreAPI.unregisterReportListener(listener);
                    } catch (Throwable cleanupError) {
                        throwable.addSuppressed(cleanupError);
                    }
                }
                logger.warn("VoiceNation-Core is not available or failed to initialize; Discord report review "
                        + "buttons will be disabled.", throwable);
            }
            logger.info("VoiceNation-Core ReportListener active: {}.", reportListenerActive ? "yes" : "no");
            boolean auditLogListenerActive = false;
            VoiceNationCoreAPI auditCoreAPI = null;
            AuditLogListener registeredAuditListener = null;
            try {
                if (server.getPluginManager().isLoaded("voicenation-core")) {
                    auditCoreAPI = VoiceNationCoreAPI.get();
                    if (auditCoreAPI == null) {
                        throw new IllegalStateException("VoiceNation-Core API is not initialized");
                    }
                    DiscordAuditLogListener discordAuditListener =
                            new DiscordAuditLogListener(config, botManager, server, logger);
                    registeredAuditListener = discordAuditListener;
                    auditCoreAPI.registerAuditLogListener(registeredAuditListener);
                    auditCoreAPI.registerBanEvasionAlertListener(discordAuditListener);
                    auditLogCoreAPI = auditCoreAPI;
                    auditLogListener = registeredAuditListener;
                    banEvasionCoreAPI = auditCoreAPI;
                    banEvasionAlertListener = discordAuditListener;
                    auditLogListenerActive = true;
                }
            } catch (Throwable throwable) {
                if (auditCoreAPI != null && registeredAuditListener != null) {
                    try {
                        auditCoreAPI.unregisterAuditLogListener(registeredAuditListener);
                    } catch (Throwable cleanupError) {
                        throwable.addSuppressed(cleanupError);
                    }
                }
                logger.warn("VoiceNation-Core audit logging could not be initialized.", throwable);
            }
            logger.info("VoiceNation-Core AuditLogListener active: {}.", auditLogListenerActive ? "yes" : "no");
            if (botManager.chatListener() != null) {
                if (server.getPluginManager().isLoaded("carbonchat")) {
                    carbonChatBridge = createCarbonChatBridge(botManager.chatListener());
                } else {
                    server.getEventManager().register(this, botManager.chatListener());
                }
            }
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder("discord").plugin(this).build(),
                    new DiscordCommand(config, database, codeCache, botManager, logger));
            luckPermsSubscription = luckPerms.getEventBus().subscribe(this, UserDataRecalculateEvent.class,
                    eventData -> rankSyncManager.sync(eventData.getUser()));
            cleanupTask = server.getScheduler().buildTask(this, codeCache::cleanExpired)
                    .repeat(Duration.ofSeconds(30))
                    .schedule();

            logger.info("VoiceNation Discord initialized.");
        } catch (IOException | RuntimeException exception) {
            logger.error("VoiceNation Discord could not be initialized.", exception);
            closeResources();
            throw new IllegalStateException("VoiceNation Discord initialization failed", exception);
        }
    }

    @Subscribe
    public void onPlayerJoin(PostLoginEvent event) {
        if (rankSyncManager != null) {
            rankSyncManager.sync(event.getPlayer().getUniqueId());
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        closeResources();
    }

    private void closeResources() {
        if (auditLogCoreAPI != null && auditLogListener != null) {
            try {
                auditLogCoreAPI.unregisterAuditLogListener(auditLogListener);
            } catch (Throwable throwable) {
                logger.warn("Could not unregister the VoiceNation-Core audit listener.", throwable);
            }
            auditLogCoreAPI = null;
            auditLogListener = null;
        }
        if (banEvasionCoreAPI != null && banEvasionAlertListener != null) {
            banEvasionCoreAPI.unregisterBanEvasionAlertListener(banEvasionAlertListener);
            banEvasionCoreAPI = null;
            banEvasionAlertListener = null;
        }
        if (voiceNationCoreAPI != null && reportReviewListener != null) {
            voiceNationCoreAPI.unregisterReportListener(reportReviewListener);
            voiceNationCoreAPI = null;
            reportReviewListener = null;
        }
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        if (luckPermsSubscription != null) {
            luckPermsSubscription.close();
            luckPermsSubscription = null;
        }
        if (carbonChatBridge != null) {
            try {
                carbonChatBridge.close();
            } catch (Exception exception) {
                logger.error("Could not unregister the CarbonChat chat listener.", exception);
            }
            carbonChatBridge = null;
        }
        if (botManager != null) {
            botManager.close();
            botManager = null;
        }
        if (database != null) {
            database.close();
            database = null;
        }
    }

    private AutoCloseable createCarbonChatBridge(ChatListener chatListener) {
        try {
            Class<?> bridgeClass = Class.forName(
                    "de.voicecrack.voiceNationDiscord.discord.CarbonChatBridge");
            return (AutoCloseable) bridgeClass.getConstructor(ChatListener.class)
                    .newInstance(chatListener);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("CarbonChat is loaded but its chat listener could not be registered.",
                    exception);
        }
    }
}
