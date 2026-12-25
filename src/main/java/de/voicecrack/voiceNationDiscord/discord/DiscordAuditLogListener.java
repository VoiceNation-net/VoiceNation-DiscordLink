package de.voicecrack.voiceNationDiscord.discord;

import com.velocitypowered.api.proxy.ProxyServer;
import de.voicecrack.voiceNationCore.api.AuditLogEntry;
import de.voicecrack.voiceNationCore.api.AuditLogListener;
import de.voicecrack.voiceNationCore.api.VoiceNationCoreAPI;
import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.slf4j.Logger;

import java.awt.Color;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

public final class DiscordAuditLogListener implements AuditLogListener {
    private static final UUID DISCORD_MODERATOR_UUID = new UUID(0L, 0L);
    private static final Color BAN_COLOR = new Color(0xE74C3C);
    private static final Color MUTE_COLOR = new Color(0xE67E22);
    private static final Color WARN_COLOR = new Color(0xF1C40F);
    private static final Color CLOSED_COLOR = new Color(0x2ECC71);

    private final PluginConfig config;
    private final BotManager botManager;
    private final VoiceNationCoreAPI coreAPI;
    private final ProxyServer server;
    private final Logger logger;

    public DiscordAuditLogListener(PluginConfig config, BotManager botManager, VoiceNationCoreAPI coreAPI,
                                   ProxyServer server, Logger logger) {
        this.config = config;
        this.botManager = botManager;
        this.coreAPI = coreAPI;
        this.server = server;
        this.logger = logger;
    }

    @Override
    public void onAuditAction(AuditLogEntry entry) {
        if (config.auditLogChannelId() == null || config.auditLogChannelId().isBlank()) {
            return;
        }
        if (entry.action() == AuditLogEntry.Action.REPORT_ACCEPTED
                || entry.action() == AuditLogEntry.Action.REPORT_DENIED) {
            sendReportAudit(entry);
            return;
        }
        sendAuditEmbed(entry, entry.proof());
    }

    private void sendReportAudit(AuditLogEntry entry) {
        if (entry.proof() != null && !entry.proof().isBlank()) {
            sendAuditEmbed(entry, entry.proof());
            return;
        }
        if (entry.reportId() == null) {
            sendAuditEmbed(entry, null);
            return;
        }

        try {
            coreAPI.getReport(entry.reportId()).whenComplete((report, error) -> {
                if (error != null) {
                    logger.error("Could not retrieve report #{} evidence for the Discord audit log.",
                            entry.reportId(), error);
                    sendAuditEmbed(entry, null);
                    return;
                }
                String evidence = report == null || report.isEmpty() ? null : report.get().replayId();
                sendAuditEmbed(entry, evidence);
            });
        } catch (RuntimeException exception) {
            logger.error("Could not retrieve report #{} evidence for the Discord audit log.",
                    entry.reportId(), exception);
            sendAuditEmbed(entry, null);
        }
    }

    private void sendAuditEmbed(AuditLogEntry entry, String evidence) {
        TextChannel channel = auditLogChannel();
        if (channel == null) {
            return;
        }

        AuditPresentation presentation = presentation(entry);
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(limit(presentation.title(), 256))
                .setColor(presentation.color())
                .addField("Action", presentation.action(), false)
                .addField("Player", field(entry.targetName()) + "\n`" + field(entry.targetUuid()) + "`", false)
                .addField("Moderator", moderator(entry), false)
                .addField("Reason", field(entry.reason()), false)
                .addField("Duration", field(entry.duration()), true);
        if (entry.punishmentId() != null) {
            builder.addField("Punishment ID", "#" + entry.punishmentId(), true);
        }
        if (entry.reportId() != null) {
            builder.addField("Report ID", "#" + entry.reportId(), true);
        }
        if (evidence != null && !evidence.isBlank()) {
            builder.addField("Evidence", evidenceField(evidence), false);
        } else {
            builder.addField("Evidence", "-", false);
        }
        if (entry.occurredAt() > 0) {
            builder.setTimestamp(Instant.ofEpochMilli(entry.occurredAt()).atOffset(ZoneOffset.UTC));
        }

        MessageEmbed embed = builder.build();
        channel.sendMessageEmbeds(embed).queue(
                ignored -> {
                },
                error -> logger.error("Could not send audit action {} to Discord channel {}.",
                        entry.action(), channel.getId(), error));
    }

    private TextChannel auditLogChannel() {
        String channelId = config.auditLogChannelId();
        if (channelId == null || channelId.isBlank()) {
            return null;
        }
        if (!channelId.matches("\\d+") || !config.guildId().matches("\\d+")) {
            logger.error("Cannot send audit logs: configured Discord guild or audit channel ID is invalid.");
            return null;
        }
        JDA jda = botManager.jda();
        if (jda == null || jda.getStatus() != JDA.Status.CONNECTED) {
            logger.error("Cannot send audit logs: the Discord bot is unavailable.");
            return null;
        }
        Guild guild = jda.getGuildById(config.guildId());
        if (guild == null) {
            logger.error("Cannot send audit logs: configured Discord guild is unavailable.");
            return null;
        }
        TextChannel channel = guild.getTextChannelById(channelId);
        if (channel == null) {
            logger.error("Cannot send audit logs: configured audit channel {} is unavailable.", channelId);
        }
        return channel;
    }

    private String moderator(AuditLogEntry entry) {
        UUID actorUuid = entry.actorUuid();
        String name = field(entry.actorName());
        boolean discord = actorUuid == null || DISCORD_MODERATOR_UUID.equals(actorUuid)
                || name.toLowerCase(java.util.Locale.ROOT).contains("(discord)");
        if (!discord && (entry.actorName() == null || entry.actorName().isBlank())) {
            name = actorUuid == null ? "Unknown" : server.getPlayer(actorUuid)
                    .map(player -> player.getUsername())
                    .orElse(actorUuid.toString());
        }
        return discord ? name + (name.toLowerCase(java.util.Locale.ROOT).contains("(discord)") ? "" : " (Discord)")
                : name + " (In-game)";
    }

    private static AuditPresentation presentation(AuditLogEntry entry) {
        return switch (entry.action()) {
            case PUNISHMENT_APPLIED -> {
                String type = field(entry.punishmentType()).toUpperCase(java.util.Locale.ROOT);
                Color color = switch (type) {
                    case "BAN" -> BAN_COLOR;
                    case "MUTE" -> MUTE_COLOR;
                    case "WARN" -> WARN_COLOR;
                    default -> Color.GRAY;
                };
                yield new AuditPresentation("Punishment Applied: " + type, type, color);
            }
            case PUNISHMENT_REVOKED ->
                    new AuditPresentation("Punishment Revoked", "Unpunish", CLOSED_COLOR);
            case REPORT_ACCEPTED ->
                    new AuditPresentation("Report Accepted", "Report Closed (Accepted)", CLOSED_COLOR);
            case REPORT_DENIED ->
                    new AuditPresentation("Report Denied", "Report Closed (Denied)", CLOSED_COLOR);
        };
    }

    private static String evidenceField(String evidence) {
        String value = field(evidence);
        try {
            URI uri = URI.create(evidence);
            if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null) {
                return "[Open evidence](" + evidence + ")";
            }
        } catch (IllegalArgumentException ignored) {
        }
        return value;
    }

    private static String field(Object value) {
        if (value == null || value.toString().isBlank()) {
            return "-";
        }
        return limit(value.toString(), 1000);
    }

    private static String limit(String value, int maximumLength) {
        return value.length() <= maximumLength ? value : value.substring(0, maximumLength - 3) + "...";
    }

    private record AuditPresentation(String title, String action, Color color) {
    }
}
