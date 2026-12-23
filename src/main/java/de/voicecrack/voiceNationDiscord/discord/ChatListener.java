package de.voicecrack.voiceNationDiscord.discord;

import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.database.LinkedAccount;
import de.voicecrack.voiceNationDiscord.utils.InGameMessageFormatter;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Webhook;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import org.slf4j.Logger;

import java.awt.Color;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class ChatListener extends ListenerAdapter {
    private static final String WEBHOOK_NAME = "VoiceNation Chat";
    private static final String DEFAULT_RANK_PREFIX = "Player |";

    private final PluginConfig config;
    private final Database database;
    private final ProxyServer server;
    private final Supplier<JDA> jdaSupplier;
    private final LuckPerms luckPerms;
    private final Logger logger;
    private final AtomicBoolean webhookLookupStarted = new AtomicBoolean();
    private volatile Webhook chatWebhook;

    public ChatListener(PluginConfig config, Database database, ProxyServer server,
                        Supplier<JDA> jdaSupplier, LuckPerms luckPerms, Logger logger) {
        this.config = config;
        this.database = database;
        this.server = server;
        this.jdaSupplier = jdaSupplier;
        this.luckPerms = luckPerms;
        this.logger = logger;
    }

    public void initializeWebhook() {
        if (!webhookLookupStarted.compareAndSet(false, true)) {
            return;
        }
        TextChannel channel = resolveChatChannel();
        if (channel == null) {
            logger.warn("Cannot configure the Minecraft chat webhook because the chat channel is unavailable.");
            return;
        }
        if (!channel.getGuild().getSelfMember().hasPermission(channel, Permission.MANAGE_WEBHOOKS)) {
            logger.warn("Missing MANAGE_WEBHOOKS permission in channel {}; Minecraft chat will use bot messages.",
                    channel.getId());
            return;
        }

        channel.retrieveWebhooks().queue(webhooks -> {
            String botId = channel.getJDA().getSelfUser().getId();
            Webhook existing = webhooks.stream()
                    .filter(webhook -> WEBHOOK_NAME.equals(webhook.getName()))
                    .filter(webhook -> {
                        var owner = webhook.getOwnerAsUser();
                        return owner != null && owner.getId().equals(botId);
                    })
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                if (existing.getToken() == null || existing.getToken().isBlank()) {
                    logger.warn("The existing VoiceNation Chat webhook has no usable token; using bot messages.");
                    return;
                }
                chatWebhook = existing;
                logger.info("Using existing Minecraft chat webhook in channel {}.", channel.getId());
                return;
            }

            channel.createWebhook(WEBHOOK_NAME).queue(webhook -> {
                chatWebhook = webhook;
                logger.info("Created Minecraft chat webhook in channel {}.", channel.getId());
            }, error -> logger.warn("Could not create a chat webhook in channel {}; using bot messages.",
                    channel.getId(), error));
        }, error -> logger.warn("Could not retrieve webhooks in channel {}; using bot messages.",
                channel.getId(), error));
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot() || event.isWebhookMessage()
                || !event.getChannel().getId().equals(config.chatChannelId())) {
            return;
        }

        String discordId = event.getAuthor().getId();
        database.findByDiscordId(discordId).whenComplete((account, error) -> {
            if (error != null) {
                logger.error("Could not check Discord chat sender {} against linked accounts.", discordId, error);
                return;
            }
            if (account.isEmpty()) {
                event.getMessage().delete().queue(
                        ignored -> {
                        },
                        failure -> logger.warn("Could not delete message from unlinked Discord user {}.", discordId, failure));
                event.getAuthor().openPrivateChannel().flatMap(channel ->
                        channel.sendMessage(config.plainMessage("link-required"))).queue(
                        ignored -> {
                        },
                        failure -> logger.warn("Could not DM unlinked Discord user {}.", discordId, failure));
                return;
            }

            forwardDiscordMessage(account.get(), event.getMessage().getContentDisplay());
        });
    }

    @Subscribe(priority = Short.MAX_VALUE)
    public void onPlayerChat(PlayerChatEvent event) {
        forwardMinecraftMessage(event.getPlayer().getUniqueId(), event.getPlayer().getUsername(),
                event.getMessage());
    }

    private void forwardDiscordMessage(LinkedAccount account, String content) {
        String messageContent = content.replace("@everyone", "everyone")
                .replace("@here", "here");
        if (messageContent.length() > 2000) {
            messageContent = messageContent.substring(0, 2000);
        }
        Component message = InGameMessageFormatter.withPrefix(
                Component.text("[Discord] ", TextColor.color(0xE03CE0))
                        .append(Component.text(account.minecraftName() + ": ", NamedTextColor.GRAY))
                        .append(Component.text(messageContent, NamedTextColor.WHITE)));
        server.getAllPlayers().forEach(player -> player.sendMessage(message));
    }

    public void onCarbonChatMessage(UUID playerId, String username, String content) {
        forwardMinecraftMessage(playerId, username, content);
    }

    private void forwardMinecraftMessage(UUID playerId, String username, String content) {
        content = sanitizeMinecraftMessage(content);
        if (content.isBlank() || content.stripLeading().startsWith("/")) {
            return;
        }
        TextChannel channel = resolveChatChannel();
        if (channel == null) {
            return;
        }

        String messageContent = content.length() > 4000 ? content.substring(0, 4000) : content;
        String webhookUsername = formatWebhookUsername(rankPrefix(playerId), username);
        Webhook webhook = chatWebhook;
        if (webhook != null) {
            webhook.sendMessage(messageContent)
                    .setUsername(webhookUsername)
                    .setAvatarUrl(avatarUrl(playerId))
                    .setAllowedMentions(List.of())
                    .queue(
                            ignored -> {
                            },
                            failure -> {
                                logger.warn("Could not send Minecraft chat through the webhook; falling back to bot message.",
                                        failure);
                                chatWebhook = null;
                                sendFallbackMessage(channel, playerId, webhookUsername, messageContent);
                            });
            return;
        }
        sendFallbackMessage(channel, playerId, webhookUsername, messageContent);
    }

    static String sanitizeMinecraftMessage(String content) {
        return stripLegacyColorCodes(content)
                .replaceAll("(?i)@everyone", "everyone")
                .replaceAll("(?i)@here", "here")
                .replaceAll("<@[^>]+>", "");
    }

    private static String stripLegacyColorCodes(String content) {
        return content.replaceAll("(?i)§[0-9a-fk-orx]", "")
                .replaceAll("(?i)&[0-9a-fk-or]", "");
    }

    static String formatWebhookUsername(String rankPrefix, String username) {
        return cleanRankPrefix(rankPrefix) + " " + username;
    }

    private String rankPrefix(UUID playerId) {
        User user = luckPerms.getUserManager().getUser(playerId);
        if (user == null) {
            return DEFAULT_RANK_PREFIX;
        }
        String primaryGroup = user.getPrimaryGroup();
        if (primaryGroup.isBlank()) {
            return DEFAULT_RANK_PREFIX;
        }
        String configuredGroup = config.rankMappings().keySet().stream()
                .filter(group -> group.equalsIgnoreCase(primaryGroup))
                .findFirst()
                .orElse(primaryGroup);
        QueryOptions queryOptions = luckPerms.getContextManager().getQueryOptions(user)
                .orElseGet(() -> luckPerms.getContextManager().getStaticQueryOptions());
        String prefix = user.getCachedData().getMetaData(queryOptions).getPrefix();
        if (prefix != null && !prefix.isBlank()) {
            return prefix;
        }

        Group group = luckPerms.getGroupManager().getGroup(configuredGroup);
        if (group == null) {
            return DEFAULT_RANK_PREFIX;
        }
        prefix = group.getCachedData().getMetaData(queryOptions).getPrefix();
        if (prefix != null && !prefix.isBlank()) {
            return prefix;
        }

        String displayName = group.getDisplayName();
        if (displayName == null || displayName.isBlank()) {
            displayName = group.getName();
        }
        if (displayName.equalsIgnoreCase("default")) {
            return DEFAULT_RANK_PREFIX;
        }
        return displayName.stripTrailing().endsWith("|") ? displayName : displayName + " |";
    }

    private static String cleanRankPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return DEFAULT_RANK_PREFIX;
        }
        String cleanPrefix = PlainTextComponentSerializer.plainText()
                .serialize(MiniMessage.miniMessage().deserialize(stripLegacyColorCodes(prefix)))
                .trim();
        if (cleanPrefix.startsWith("[") && cleanPrefix.endsWith("]")) {
            cleanPrefix = cleanPrefix.substring(1, cleanPrefix.length() - 1).trim();
        }
        return cleanPrefix.isBlank() || cleanPrefix.equalsIgnoreCase("default")
                ? DEFAULT_RANK_PREFIX
                : cleanPrefix;
    }

    private void sendFallbackMessage(TextChannel channel, UUID playerId, String username, String content) {
        EmbedBuilder embed = new EmbedBuilder()
                .setAuthor(username, null, avatarUrl(playerId))
                .setDescription(content)
                .setColor(new Color(0xE03CE0));
        channel.sendMessageEmbeds(embed.build()).setAllowedMentions(List.of()).queue(
                ignored -> {
                },
                failure -> logger.warn("Could not forward Minecraft chat from {} to Discord.",
                        username, failure));
    }

    private String avatarUrl(UUID playerId) {
        return "https://mc-heads.net/avatar/" + playerId + "/128";
    }

    private TextChannel resolveChatChannel() {
        if (!config.guildId().matches("\\d+") || !config.chatChannelId().matches("\\d+")) {
            return null;
        }
        JDA jda = jdaSupplier.get();
        if (jda == null || jda.getStatus() == JDA.Status.SHUTDOWN) {
            return null;
        }
        var guild = jda.getGuildById(config.guildId());
        return guild == null ? null : guild.getTextChannelById(config.chatChannelId());
    }
}
