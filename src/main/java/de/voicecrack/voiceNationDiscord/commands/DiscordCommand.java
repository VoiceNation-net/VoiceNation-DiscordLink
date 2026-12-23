package de.voicecrack.voiceNationDiscord.commands;

import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.discord.BotManager;
import de.voicecrack.voiceNationDiscord.utils.CodeCacheManager;
import de.voicecrack.voiceNationDiscord.utils.InGameMessageFormatter;
import com.velocitypowered.api.command.CommandSource;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import org.slf4j.Logger;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class DiscordCommand implements SimpleCommand {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final PluginConfig config;
    private final Database database;
    private final CodeCacheManager codeCache;
    private final BotManager botManager;
    private final Logger logger;

    public DiscordCommand(PluginConfig config, Database database, CodeCacheManager codeCache,
                          BotManager botManager, Logger logger) {
        this.config = config;
        this.database = database;
        this.codeCache = codeCache;
        this.botManager = botManager;
        this.logger = logger;
    }

    @Override
    public void execute(Invocation invocation) {
        String[] arguments = invocation.arguments();
        if (arguments.length == 0) {
            Component invite = MINI_MESSAGE.deserialize(
                            "<gray>Join the official <gradient:#E03CE0:#9C1FB8>VoiceNation</gradient> Discord: </gray>")
                    .append(MINI_MESSAGE.deserialize(
                                    "<#E03CE0><underlined>discord.voicenation.net</underlined></#E03CE0>")
                            .clickEvent(ClickEvent.openUrl(config.inviteUrl()))
                            .hoverEvent(HoverEvent.showText(MINI_MESSAGE.deserialize(
                                    "<#E03CE0>Click to open the Discord server</#E03CE0>"))))
                    .append(MINI_MESSAGE.deserialize(
                            "<newline><gray>Link your account with <#E03CE0>/discord link</#E03CE0> "
                                    + "to sync your ranks and chat on Discord.</gray>"));
            sendPadded(invocation.source(), invite);
            return;
        }

        switch (arguments[0].toLowerCase(Locale.ROOT)) {
            case "link" -> link(invocation);
            case "unlink" -> unlink(invocation);
            case "panel" -> sendPanel(invocation);
            default -> sendMessage(invocation.source(), Component.text("Usage: /discord [link|unlink|panel]",
                    NamedTextColor.GRAY));
        }
    }

    private void link(Invocation invocation) {
        Player player = player(invocation);
        if (player == null) {
            return;
        }
        database.findByUuid(player.getUniqueId()).whenComplete((account, error) -> {
            if (error != null) {
                logger.error("Could not check link status for player {}.", player.getUniqueId(), error);
                sendPadded(player, config.message("discord-unavailable"));
                return;
            }
            if (account.isPresent()) {
                sendPadded(player, config.message("already-linked"));
                return;
            }
            if (botManager.isUnavailable()) {
                sendPadded(player, config.message("discord-unavailable"));
                return;
            }
            CodeCacheManager.LinkCode linkCode = codeCache.getOrCreate(player.getUniqueId(), player.getUsername());
            String code = linkCode.code();
            Component codeComponent = Component.text(code)
                    .color(TextColor.color(0xE03CE0))
                    .clickEvent(ClickEvent.copyToClipboard(code))
                    .hoverEvent(HoverEvent.showText(MINI_MESSAGE.deserialize(
                            "<green>Click to copy the code</green>")));
            long remainingNanos = codeCache.remainingNanos(linkCode);
            long seconds = remainingNanos == 0 ? 0
                    : TimeUnit.NANOSECONDS.toSeconds(remainingNanos - 1) + 1;
            String remaining = formatRemainingTime(seconds);
            sendPadded(player, config.message("code-created").append(codeComponent)
                    .append(Component.newline())
                    .append(config.message("code-instructions", "time", remaining)));
        });
    }

    private String formatRemainingTime(long remainingSeconds) {
        long minutes = remainingSeconds / 60;
        long seconds = remainingSeconds % 60;
        if (minutes == 0 && seconds == 0) {
            return "less than 1 second";
        }
        if (minutes == 0) {
            return seconds + " sec";
        }
        return seconds == 0 ? minutes + " min" : minutes + " min " + seconds + " sec";
    }

    private void unlink(Invocation invocation) {
        Player player = player(invocation);
        if (player == null) {
            return;
        }
        database.unlinkAccount(player.getUniqueId()).whenComplete((account, error) -> {
            if (error != null) {
                logger.error("Could not unlink Minecraft account for player {}.", player.getUniqueId(), error);
                sendPadded(player, config.message("discord-unavailable"));
                return;
            }
            if (account.isEmpty()) {
                sendPadded(player, config.message("unlink-missing"));
                return;
            }

            codeCache.removeForPlayer(player.getUniqueId());
            if (botManager.isUnavailable()) {
                logger.warn("Deleted link for {}, but Discord role cleanup is unavailable.", player.getUniqueId());
                sendPadded(player, config.message("discord-unavailable"));
                return;
            }
            botManager.removeLinkedRoles(account.get().discordId()).whenComplete((ignored, roleError) -> {
                if (roleError != null) {
                    logger.error("Account link for {} was deleted, but Discord role cleanup failed.",
                            player.getUniqueId(), roleError);
                    sendPadded(player, config.message("discord-unavailable"));
                    return;
                }
                sendPadded(player, config.message("unlink-success"));
            });
        });
    }

    private void sendPadded(com.velocitypowered.api.command.CommandSource source, Component message) {
        source.sendMessage(Component.empty());
        sendMessage(source, message);
        source.sendMessage(Component.empty());
    }

    private void sendMessage(CommandSource source, Component message) {
        source.sendMessage(source instanceof Player ? InGameMessageFormatter.withPrefix(message) : message);
    }

    private void sendPanel(Invocation invocation) {
        if (!invocation.source().hasPermission("voicenation.discord.admin")) {
            sendMessage(invocation.source(), Component.text("You don't have permission to do that.",
                    NamedTextColor.RED));
            return;
        }
        if (botManager.isUnavailable()) {
            sendMessage(invocation.source(), config.message("discord-unavailable"));
            return;
        }
        botManager.sendPanel().whenComplete((ignored, error) -> {
            if (error != null) {
                logger.error("Could not send Discord linking panel.", error);
                sendMessage(invocation.source(), config.message("panel-error"));
            } else {
                sendMessage(invocation.source(), config.message("panel-sent"));
            }
        });
    }

    private Player player(Invocation invocation) {
        if (invocation.source() instanceof Player player) {
            return player;
        }
        sendMessage(invocation.source(), config.message("player-only"));
        return null;
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        List<String> suggestions = List.of("link", "unlink", "panel");
        String[] arguments = invocation.arguments();
        if (arguments.length == 0) {
            return availableSuggestions(invocation, suggestions);
        }
        if (arguments.length == 1) {
            String prefix = arguments[0].toLowerCase(Locale.ROOT);
            return availableSuggestions(invocation, suggestions).stream()
                    .filter(suggestion -> suggestion.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private List<String> availableSuggestions(Invocation invocation, List<String> suggestions) {
        if (invocation.source().hasPermission("voicenation.discord.admin")) {
            return suggestions;
        }
        return suggestions.stream()
                .filter(suggestion -> !suggestion.equals("panel"))
                .toList();
    }
}
