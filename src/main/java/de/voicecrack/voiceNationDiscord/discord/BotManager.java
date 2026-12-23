package de.voicecrack.voiceNationDiscord.discord;

import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.luckperms.RankSyncManager;
import de.voicecrack.voiceNationDiscord.utils.CodeCacheManager;
import com.velocitypowered.api.proxy.ProxyServer;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.luckperms.api.LuckPerms;
import org.slf4j.Logger;

import java.awt.Color;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.jetbrains.annotations.NotNull;

public final class BotManager extends ListenerAdapter implements AutoCloseable {
    public static final String LINK_BUTTON_ID = "link_account";

    private final PluginConfig config;
    private final Logger logger;
    private final CompletableFuture<Void> readyFuture = new CompletableFuture<>();
    private volatile JDA jda;
    private volatile ChatListener chatListener;

    public BotManager(PluginConfig config, Logger logger) {
        this.config = config;
        this.logger = logger;
    }

    public void start(Database database, CodeCacheManager codeCache, RankSyncManager rankSync,
                      ProxyServer server, LuckPerms luckPerms) {
        if (jda != null) {
            throw new IllegalStateException("Discord bot has already been started");
        }
        if (isPlaceholder(config.botToken()) || !config.botToken().matches("[A-Za-z0-9._-]+\\.[A-Za-z0-9._-]+\\.[A-Za-z0-9._-]+")) {
            logger.warn("Discord bot token is not configured; Discord integration remains disabled.");
            return;
        }

        try {
            chatListener = new ChatListener(config, database, server, this::jda, luckPerms, logger);
            jda = JDABuilder.createDefault(config.botToken())
                    .enableIntents(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT, GatewayIntent.GUILD_MEMBERS)
                    .addEventListeners(
                            this,
                            new ModalListener(config, database, codeCache, rankSync, logger),
                            chatListener)
                    .build();
        } catch (RuntimeException exception) {
            logger.error("Could not start the Discord bot.", exception);
            throw exception;
        }
    }

    private boolean isPlaceholder(String value) {
        return value == null || value.isBlank() || value.startsWith("YOUR_");
    }

    public boolean isUnavailable() {
        return jda == null || jda.getStatus() != JDA.Status.CONNECTED;
    }

    @Override
    public void onReady(@NotNull ReadyEvent event) {
        readyFuture.complete(null);
        if (chatListener != null) {
            chatListener.initializeWebhook();
        }
        if (!config.guildId().matches("\\d+") || !config.linkChannelId().matches("\\d+")) {
            logger.error("Cannot check linking panel: configured guild or link channel ID is invalid.");
            return;
        }
        Guild guild = event.getJDA().getGuildById(config.guildId());
        if (guild == null) {
            logger.error("Cannot check linking panel: configured guild or link channel is unavailable.");
            return;
        }
        TextChannel channel = guild.getTextChannelById(config.linkChannelId());
        if (channel == null) {
            logger.error("Cannot check linking panel: configured link channel {} is unavailable.",
                    config.linkChannelId());
            return;
        }

        channel.getIterableHistory().takeAsync(100).whenComplete((messages, error) -> {
            if (error != null) {
                logger.error("Could not check the Discord linking channel for an existing panel.", error);
                return;
            }
            String botId = event.getJDA().getSelfUser().getId();
            boolean panelExists = messages.stream().anyMatch(message ->
                    message.getAuthor().getId().equals(botId) && hasLinkButton(message));
            if (panelExists) {
                logger.info("Found an existing Discord linking panel in channel {}.", channel.getId());
                return;
            }
            sendPanel().whenComplete((ignored, sendError) -> {
                if (sendError != null) {
                    logger.error("Could not automatically post the Discord linking panel.", sendError);
                } else {
                    logger.info("Automatically posted the Discord linking panel in channel {}.", channel.getId());
                }
            });
        });
    }

    private boolean hasLinkButton(Message message) {
        return message.getButtons().stream()
                .anyMatch(button -> LINK_BUTTON_ID.equals(button.getId()));
    }

    public CompletableFuture<Void> sendPanel() {
        Guild guild = getGuild();
        if (guild == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured Discord guild is unavailable"));
        }
        if (!config.linkChannelId().matches("\\d+")) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured link channel ID is invalid"));
        }
        TextChannel channel = guild.getTextChannelById(config.linkChannelId());
        if (channel == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured link channel is unavailable"));
        }

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("Link your Minecraft account")
                .setDescription("Run **/discord link** in Minecraft, then enter the six-digit code below.")
                .setColor(new Color(0xE03CE0))
                .setFooter("VoiceNation • Secure account linking");
        MessageCreateData message = new MessageCreateBuilder()
                .setEmbeds(embed.build())
                .setActionRow(Button.success(LINK_BUTTON_ID, "Link account"))
                .build();
        return channel.sendMessage(message).submit().thenApply(ignored -> null);
    }

    public CompletableFuture<Void> removeLinkedRoles(String discordId) {
        Guild guild = getGuild();
        if (guild == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured Discord guild is unavailable"));
        }
        if (!config.verifiedRoleId().matches("\\d+")) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured verified role ID is invalid"));
        }
        Role verifiedRole = guild.getRoleById(config.verifiedRoleId());
        if (verifiedRole == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Configured verified role is unavailable"));
        }
        return guild.retrieveMemberById(discordId).submit().thenCompose(member -> {
            Collection<Role> roles = new LinkedHashSet<>();
            roles.add(verifiedRole);
            config.rankMappings().values().stream()
                    .filter(roleId -> roleId.matches("\\d+"))
                    .map(guild::getRoleById)
                    .filter(Objects::nonNull)
                    .forEach(roles::add);
            return guild.modifyMemberRoles(member, List.of(), roles).submit();
        }).thenApply(ignored -> null);
    }

    public ChatListener chatListener() {
        return chatListener;
    }

    public JDA jda() {
        return jda;
    }

    public void addEventListener(Object listener) {
        if (jda != null) {
            jda.addEventListener(listener);
        }
    }

    public CompletableFuture<Void> readyFuture() {
        return readyFuture;
    }

    private Guild getGuild() {
        if (isUnavailable() || !config.guildId().matches("\\d+")) {
            return null;
        }
        return jda.getGuildById(config.guildId());
    }

    @Override
    public void close() {
        if (jda != null) {
            jda.shutdown();
        }
    }
}
