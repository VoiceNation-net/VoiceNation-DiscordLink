package de.voicecrack.voiceNationDiscord.discord;

import de.voicecrack.voiceNationCore.api.ReportListener;
import de.voicecrack.voiceNationCore.api.VoiceNationCoreAPI;
import de.voicecrack.voiceNationCore.models.ReportData;
import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.utils.FileUpload;
import org.slf4j.Logger;

import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class ReportReviewListener extends ListenerAdapter implements ReportListener {
    private static final String REVIEW_BUTTON_PREFIX = "vn_report_review:";
    private static final String ACTION_MENU_PREFIX = "vn_report_action:";
    private static final String PERMISSION_DENIED = "You do not have permission to review reports.";
    private static final String CORE_UNAVAILABLE =
            "Report review is temporarily unavailable. Please try again later.";
    private static final String CHAT_LOG_FILE_NAME = "report-chat-log.txt";
    private static final List<String> PUNISHMENT_CATEGORIES =
            List.of("chat_minor", "toxicity", "advertising", "bugusing", "cheating", "ban_evasion");
    private static final Emoji REVIEW_EMOJI = Emoji.fromUnicode("\uD83D\uDD0D");
    private static final int MAX_EMBED_LENGTH = 5900;

    private final PluginConfig config;
    private final BotManager botManager;
    private final Logger logger;
    private final ConcurrentHashMap<Integer, String> reportMessageIds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, ReportData> pendingResolutions = new ConcurrentHashMap<>();

    public ReportReviewListener(PluginConfig config, BotManager botManager, Logger logger) {
        this.config = config;
        this.botManager = botManager;
        this.logger = logger;
    }

    @Override
    public void onNewReport(ReportData report) {
        JDA jda = botManager.jda();
        if (jda == null || jda.getStatus() == JDA.Status.SHUTDOWN) {
            logger.error("Could not post report #{} because the Discord bot is unavailable.", report.id());
            return;
        }

        botManager.readyFuture().whenComplete((ignored, error) -> {
            if (error != null) {
                logger.error("Could not wait for Discord before posting report #{}.", report.id(), error);
                return;
            }
            sendNewReport(report);
        });
    }

    @Override
    public void onReportResolved(ReportData report) {
        pendingResolutions.put(report.id(), report);
        updateReportMessage(report);
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String componentId = event.getComponentId();
        if (!componentId.startsWith(REVIEW_BUTTON_PREFIX)) {
            return;
        }

        Integer reportId = parseReportId(componentId, REVIEW_BUTTON_PREFIX);
        if (reportId == null) {
            event.reply("This report action is invalid.").setEphemeral(true).queue();
            return;
        }
        if (!hasStaffPermission(event.getGuild(), event.getMember())) {
            event.reply(PERMISSION_DENIED).setEphemeral(true).queue();
            return;
        }

        event.deferReply(true).queue(hook -> loadReportForReview(hook, reportId),
                error -> logger.error("Could not acknowledge review request for report #{}.", reportId, error));
    }

    @Override
    public void onStringSelectInteraction(StringSelectInteractionEvent event) {
        String componentId = event.getComponentId();
        if (!componentId.startsWith(ACTION_MENU_PREFIX)) {
            return;
        }

        Integer reportId = parseReportId(componentId, ACTION_MENU_PREFIX);
        if (reportId == null) {
            event.reply("This report action is invalid.").setEphemeral(true).queue();
            return;
        }
        if (!hasStaffPermission(event.getGuild(), event.getMember())) {
            event.reply(PERMISSION_DENIED).setEphemeral(true).queue();
            return;
        }
        if (event.getValues().isEmpty()) {
            event.reply("No report action was selected.").setEphemeral(true).queue();
            return;
        }

        String action = event.getValues().get(0);
        if (!action.equals("deny") && !action.startsWith("punish:")) {
            event.reply("That report action is invalid.").setEphemeral(true).queue();
            return;
        }
        if (action.startsWith("punish:")
                && !PUNISHMENT_CATEGORIES.contains(action.substring("punish:".length()))) {
            event.reply("That report action is invalid.").setEphemeral(true).queue();
            return;
        }

        String handledBy = event.getUser().getName() + " (Discord)";
        event.deferReply(true).queue(hook -> {
            VoiceNationCoreAPI coreAPI = availableCoreAPI();
            if (coreAPI == null) {
                editEphemeralReply(hook, CORE_UNAVAILABLE);
                return;
            }
            if (action.equals("deny")) {
                try {
                    coreAPI.denyReport(reportId, handledBy).whenComplete((closed, error) -> {
                        if (error != null) {
                            logger.error("Could not deny report #{} from Discord.", reportId, error);
                            editEphemeralReply(hook, "Could not close this report because of an internal error.");
                        } else if (Boolean.TRUE.equals(closed)) {
                            editEphemeralReply(hook, "Report #" + reportId + " has been closed with no violation.");
                        } else {
                            editEphemeralReply(hook, "This report has already been handled.");
                        }
                    });
                } catch (Throwable throwable) {
                    logger.warn("VoiceNation-Core became unavailable while denying report #{}.", reportId, throwable);
                    editEphemeralReply(hook, CORE_UNAVAILABLE);
                }
                return;
            }

            String category = action.substring("punish:".length());
            try {
                coreAPI.acceptReportAndPunish(reportId, category, handledBy).whenComplete((result, error) -> {
                    if (error != null) {
                        logger.error("Could not apply punishment for report #{} from Discord.", reportId, error);
                        editEphemeralReply(hook, "Could not apply the punishment because of an internal error.");
                    } else if (result != null) {
                        String targetName = result.report().targetName();
                        editEphemeralReply(hook, "Escalation punishment applied to " + targetName
                                + " for " + category + ".");
                    } else {
                        logger.error("VoiceNation-Core returned no punishment result for report #{}.", reportId);
                        editEphemeralReply(hook, "Could not confirm the punishment for this report.");
                    }
                });
            } catch (Throwable throwable) {
                logger.warn("VoiceNation-Core became unavailable while punishing report #{}.", reportId, throwable);
                editEphemeralReply(hook, CORE_UNAVAILABLE);
            }
        }, error -> logger.error("Could not acknowledge report action for report #{}.", reportId, error));
    }

    private void sendNewReport(ReportData report) {
        TextChannel channel = reportChannel();
        if (channel == null) {
            logger.error("Could not post report #{} because the configured report channel is unavailable.",
                    report.id());
            return;
        }

        BuiltEmbed builtEmbed = buildReportEmbed(report, false, lastMessages(report.chatLog()));
        MessageCreateAction message = channel.sendMessageEmbeds(builtEmbed.embed())
                .setActionRow(reviewButton(report.id()));
        message.queue(sentMessage -> {
            reportMessageIds.put(report.id(), sentMessage.getId());
            ReportData resolvedReport = pendingResolutions.get(report.id());
            if (resolvedReport != null) {
                updateReportMessage(resolvedReport);
            }
        }, error -> logger.error("Could not post report #{} to Discord.", report.id(), error));
        if (!builtEmbed.completeChatLog()) {
            logger.warn("The chat log for report #{} exceeded Discord embed limits and could not be fully displayed.",
                    report.id());
        }
    }

    private void loadReportForReview(InteractionHook hook, int reportId) {
        VoiceNationCoreAPI coreAPI = availableCoreAPI();
        if (coreAPI == null) {
            editEphemeralReply(hook, CORE_UNAVAILABLE);
            return;
        }
        try {
            coreAPI.getReport(reportId).whenComplete((result, error) -> {
                if (error != null) {
                    logger.error("Could not load report #{} for Discord review.", reportId, error);
                    editEphemeralReply(hook, "Could not load this report right now.");
                    return;
                }
                Optional<ReportData> report = result == null ? Optional.empty() : result;
                if (report.isEmpty()) {
                    editEphemeralReply(hook, "This report could not be found.");
                    return;
                }
                ReportData reportData = report.get();
                if (!"OPEN".equalsIgnoreCase(reportData.status())) {
                    String handledBy = reportData.handledBy() == null || reportData.handledBy().isBlank()
                            ? "an unknown moderator" : reportData.handledBy();
                    editEphemeralReply(hook, "This report has already been handled by " + handledBy + ".");
                    return;
                }

                String chatLog = safe(reportData.chatLog());
                BuiltEmbed builtEmbed = buildReportEmbed(reportData, false, chatLog);
                StringSelectMenu menu = reportActionMenu(reportId);
                hook.editOriginalEmbeds(builtEmbed.embed())
                        .setComponents(ActionRow.of(menu))
                        .queue(ignored -> {
                            if (!builtEmbed.completeChatLog() && !chatLog.isBlank()) {
                                FileUpload chatLogFile = FileUpload.fromData(
                                        chatLog.getBytes(StandardCharsets.UTF_8),
                                        "report-" + reportId + "-" + CHAT_LOG_FILE_NAME);
                                hook.sendMessage("The full chat log is attached.")
                                        .addFiles(chatLogFile)
                                        .setEphemeral(true)
                                        .queue(sent -> {
                                        }, failure -> logger.error(
                                                "Could not attach the full chat log for report #{}.", reportId, failure));
                            }
                        }, failure -> logger.error("Could not display report #{} in the Discord review menu.",
                                reportId, failure));
            });
        } catch (Throwable throwable) {
            logger.warn("VoiceNation-Core became unavailable while loading report #{}.", reportId, throwable);
            editEphemeralReply(hook, CORE_UNAVAILABLE);
        }
    }

    private VoiceNationCoreAPI availableCoreAPI() {
        try {
            return VoiceNationCoreAPI.get();
        } catch (Throwable throwable) {
            logger.warn("VoiceNation-Core is unavailable during a Discord report interaction.", throwable);
            return null;
        }
    }

    private void updateReportMessage(ReportData report) {
        String messageId = reportMessageIds.get(report.id());
        if (messageId == null || messageId.isBlank()) {
            messageId = report.discordMessageId();
        }
        if (messageId == null || messageId.isBlank()) {
            return;
        }

        TextChannel channel = reportChannel();
        if (channel == null) {
            logger.error("Could not synchronize resolved report #{} because the report channel is unavailable.",
                    report.id());
            return;
        }

        BuiltEmbed builtEmbed = buildReportEmbed(report, true, lastMessages(report.chatLog()));
        Button disabledButton = reviewButton(report.id()).asDisabled();
        channel.retrieveMessageById(messageId).queue(
                message -> editResolvedMessage(message, report, builtEmbed.embed(), disabledButton),
                error -> logger.error("Could not find the original Discord message for report #{}.",
                        report.id(), error));
    }

    private void editResolvedMessage(Message message, ReportData report,
                                     net.dv8tion.jda.api.entities.MessageEmbed embed, Button disabledButton) {
        message.editMessageEmbeds(embed)
                .setComponents(ActionRow.of(disabledButton))
                .queue(ignored -> pendingResolutions.remove(report.id()),
                        error -> logger.error("Could not update the Discord message for resolved report #{}.",
                                report.id(), error));
    }

    private boolean hasStaffPermission(Guild guild, Member member) {
        if (guild == null || member == null || !guild.getId().equals(config.guildId())) {
            return false;
        }
        return member.getRoles().stream()
                .map(Role::getId)
                .anyMatch(config.staffRoleIds()::contains);
    }

    private TextChannel reportChannel() {
        if (!config.guildId().matches("\\d+") || !config.reportChannelId().matches("\\d+")) {
            return null;
        }
        JDA jda = botManager.jda();
        if (jda == null || jda.getStatus() != JDA.Status.CONNECTED) {
            return null;
        }
        Guild guild = jda.getGuildById(config.guildId());
        return guild == null ? null : guild.getTextChannelById(config.reportChannelId());
    }

    private static BuiltEmbed buildReportEmbed(ReportData report, boolean resolved, String chatLog) {
        String title = limit("Report #" + report.id() + " | " + safe(report.reportType()), 256);
        Color color = new Color(0xE03CE0);
        if (resolved && "ACCEPTED".equalsIgnoreCase(report.status())) {
            color = new Color(0x2ECC71);
        } else if (resolved && "DENIED".equalsIgnoreCase(report.status())) {
            color = new Color(0xE74C3C);
        }

        EmbedBuilder builder = new EmbedBuilder().setTitle(title).setColor(color);
        int usedCharacters = title.length();
        int fieldCount = 0;
        usedCharacters += addField(builder, "Reported Player", report.targetName());
        usedCharacters += addField(builder, "Reporter", report.reporterName());
        usedCharacters += addField(builder, "Server", report.serverName());
        usedCharacters += addField(builder, "Reason", report.reason());
        usedCharacters += addField(builder, "Evidence", report.evidence());
        fieldCount += 5;

        if (report.replayId() != null && !report.replayId().isBlank()) {
            usedCharacters += addField(builder, "Replay ID", report.replayId());
            fieldCount++;
        }
        if (resolved) {
            String handledBy = report.handledBy() == null || report.handledBy().isBlank()
                    ? "Unknown" : report.handledBy();
            usedCharacters += addField(builder, "Handled by", handledBy);
            fieldCount++;
        }

        ChatLogResult chatResult = addChatLogFields(builder, chatLog, usedCharacters, fieldCount);
        return new BuiltEmbed(builder.build(), chatResult.complete());
    }

    private static int addField(EmbedBuilder builder, String name, String value) {
        String fieldValue = limit(safe(value), 900);
        builder.addField(name, fieldValue.isBlank() ? "-" : fieldValue, false);
        return name.length() + Math.max(fieldValue.length(), 1);
    }

    private static ChatLogResult addChatLogFields(EmbedBuilder builder, String chatLog,
                                                   int usedCharacters, int fieldCount) {
        if (chatLog == null || chatLog.isBlank()) {
            return new ChatLogResult(true);
        }

        int fenceLength = Math.max(3, longestBacktickRun(chatLog) + 1);
        String fence = "`".repeat(fenceLength);
        int wrapperLength = fence.length() * 2 + 6;
        int position = 0;
        int chunkNumber = 0;
        while (position < chatLog.length() && fieldCount < 25) {
            String fieldName = chunkNumber == 0 ? "Chat Log" : "Chat Log (continued)";
            int payloadLength = Math.min(1024 - wrapperLength,
                    MAX_EMBED_LENGTH - usedCharacters - fieldName.length() - wrapperLength);
            if (payloadLength <= 0) {
                break;
            }

            int end = Math.min(chatLog.length(), position + payloadLength);
            if (end < chatLog.length()) {
                int lineBreak = chatLog.lastIndexOf('\n', end - 1);
                if (lineBreak > position) {
                    end = lineBreak + 1;
                }
            }
            String value = fence + "text\n" + chatLog.substring(position, end) + "\n" + fence;
            builder.addField(fieldName, value, false);
            usedCharacters += fieldName.length() + value.length();
            fieldCount++;
            chunkNumber++;
            position = end;
        }
        return new ChatLogResult(position == chatLog.length());
    }

    private static int longestBacktickRun(String text) {
        int longest = 0;
        int current = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '`') {
                current++;
                longest = Math.max(longest, current);
            } else {
                current = 0;
            }
        }
        return longest;
    }

    private static String lastMessages(String chatLog) {
        if (chatLog == null || chatLog.isBlank()) {
            return "";
        }
        List<String> messages = chatLog.lines().toList();
        int first = Math.max(0, messages.size() - 15);
        return String.join("\n", messages.subList(first, messages.size()));
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String limit(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    private static Integer parseReportId(String componentId, String prefix) {
        try {
            int id = Integer.parseInt(componentId.substring(prefix.length()));
            return id > 0 ? id : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static Button reviewButton(int reportId) {
        return Button.primary(REVIEW_BUTTON_PREFIX + reportId, "Review Report")
                .withEmoji(REVIEW_EMOJI);
    }

    private static StringSelectMenu reportActionMenu(int reportId) {
        return StringSelectMenu.create(ACTION_MENU_PREFIX + reportId)
                .setPlaceholder("Select an action for this report...")
                .addOption("Punish: Minor Chat Violation", "punish:chat_minor")
                .addOption("Punish: Toxic Behavior", "punish:toxicity")
                .addOption("Punish: Advertising", "punish:advertising")
                .addOption("Punish: Bug Abuse", "punish:bugusing")
                .addOption("Punish: Cheating", "punish:cheating")
                .addOption("Punish: Ban Evasion", "punish:ban_evasion")
                .addOption("Deny Report (No Violation)", "deny")
                .build();
    }

    private void editEphemeralReply(InteractionHook hook, String content) {
        hook.editOriginal(content).queue(
                ignored -> {
                },
                error -> logger.error("Could not update an ephemeral Discord report response.", error));
    }

    private record BuiltEmbed(net.dv8tion.jda.api.entities.MessageEmbed embed, boolean completeChatLog) {
    }

    private record ChatLogResult(boolean complete) {
    }
}
