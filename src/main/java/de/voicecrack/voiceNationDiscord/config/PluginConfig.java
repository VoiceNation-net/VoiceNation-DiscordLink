package de.voicecrack.voiceNationDiscord.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PluginConfig {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final String DEFAULT_CODE_INSTRUCTIONS = "<gray><newline>"
            + "<green>1.</green> Click the code above to copy it.<newline>"
            + "<green>2.</green> In the Discord linking channel, click "
            + "<#E03CE0>Link account</#E03CE0>.<newline>"
            + "<green>3.</green> Enter the code in the dialog. It is valid for "
            + "<#E03CE0>%time%</#E03CE0> (up to 5 minutes).</gray>";

    private final String botToken;
    private final String guildId;
    private final String linkChannelId;
    private final String chatChannelId;
    private final String reportChannelId;
    private final String auditLogChannelId;
    private final List<String> staffRoleIds;
    private final String verifiedRoleId;
    private final String inviteUrl;
    private final Map<String, String> rankMappings;
    private final Map<String, String> messages;

    private PluginConfig(Map<String, Object> values) {
        botToken = value(values, "bot-token", "YOUR_BOT_TOKEN");
        guildId = value(values, "guild-id", "YOUR_DISCORD_SERVER_ID");
        linkChannelId = value(values, "link-channel-id", "YOUR_LINK_CHANNEL_ID");
        chatChannelId = value(values, "chat-channel-id", "YOUR_CHAT_CHANNEL_ID");
        reportChannelId = value(values, "report-channel-id", "YOUR_REPORT_CHANNEL_ID");
        auditLogChannelId = value(values, "audit-log-channel-id", "");
        staffRoleIds = stringList(values.get("staff-role-ids"));
        verifiedRoleId = value(values, "verified-role-id", "YOUR_VERIFIED_ROLE_ID");
        inviteUrl = value(values, "discord-invite-url", "https://discord.voicenation.net");
        rankMappings = stringMap(values.get("rank-mappings"));
        messages = stringMap(values.get("messages"));
    }

    public static PluginConfig load(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        Path configFile = dataDirectory.resolve("config.yml");
        if (Files.notExists(configFile)) {
            try (InputStream defaults = PluginConfig.class.getResourceAsStream("/config.yml")) {
                if (defaults == null) {
                    throw new IOException("Bundled config.yml is missing");
                }
                Files.copy(defaults, configFile);
            }
        }

        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        String configContents = Files.readString(configFile, StandardCharsets.UTF_8);
        Object loaded = yaml.load(configContents);
        if (!(loaded instanceof Map<?, ?> source)) {
            throw new IOException("config.yml must contain a YAML mapping");
        }
        Map<String, Object> values = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key instanceof String stringKey) {
                values.put(stringKey, value);
            }
        });
        migrateReportSettings(configFile, source, values);
        return new PluginConfig(values);
    }

    private static void migrateReportSettings(Path configFile, Map<?, ?> source,
                                              Map<String, Object> values) throws IOException {
        StringBuilder additions = new StringBuilder();
        if (!source.containsKey("report-channel-id")) {
            additions.append("report-channel-id: \"YOUR_REPORT_CHANNEL_ID\"\n");
            values.put("report-channel-id", "YOUR_REPORT_CHANNEL_ID");
        }
        if (!source.containsKey("staff-role-ids")) {
            additions.append("staff-role-ids:\n")
                    .append("  - \"DISCORD_ROLE_ID_STAFF\"\n");
            values.put("staff-role-ids", List.of("DISCORD_ROLE_ID_STAFF"));
        }
        if (!source.containsKey("audit-log-channel-id")) {
            additions.append("audit-log-channel-id: \"\"\n");
            values.put("audit-log-channel-id", "");
        }
        if (additions.isEmpty()) {
            return;
        }

        String existingConfig = Files.readString(configFile, StandardCharsets.UTF_8);
        String separator = existingConfig.isEmpty() || existingConfig.endsWith("\n")
                || existingConfig.endsWith("\r") ? "" : "\n";
        Files.writeString(configFile, existingConfig + separator + additions, StandardCharsets.UTF_8);
    }

    private static String value(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        return value instanceof String string ? string : fallback;
    }

    private static Map<String, String> stringMap(Object value) {
        Map<String, String> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> source) {
            source.forEach((key, item) -> {
                if (key instanceof String stringKey && item instanceof String stringValue) {
                    result.put(stringKey, stringValue);
                }
            });
        }
        return Map.copyOf(result);
    }

    private static List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> source) {
            for (Object item : source) {
                if (item instanceof String string && !string.isBlank()) {
                    result.add(string);
                } else if (item instanceof Number number) {
                    result.add(number.toString());
                }
            }
        }
        return List.copyOf(result);
    }

    public Component message(String key) {
        return MINI_MESSAGE.deserialize(rawMessage(key));
    }

    public Component message(String key, String placeholder, String value) {
        return MINI_MESSAGE.deserialize(rawMessage(key).replace("%" + placeholder + "%", value));
    }

    public String rawMessage(String key) {
        if (key.equals("code-instructions")) {
            return messages.getOrDefault(key, DEFAULT_CODE_INSTRUCTIONS);
        }
        return messages.getOrDefault(key, "<red>An error occurred.</red>");
    }

    public String plainMessage(String key) {
        return PlainTextComponentSerializer.plainText().serialize(message(key));
    }

    public String botToken() {
        return botToken;
    }

    public String guildId() {
        return guildId;
    }

    public String linkChannelId() {
        return linkChannelId;
    }

    public String chatChannelId() {
        return chatChannelId;
    }

    public String reportChannelId() {
        return reportChannelId;
    }

    public String auditLogChannelId() {
        return auditLogChannelId;
    }

    public List<String> staffRoleIds() {
        return staffRoleIds;
    }

    public String verifiedRoleId() {
        return verifiedRoleId;
    }

    public String inviteUrl() {
        return inviteUrl;
    }

    public Map<String, String> rankMappings() {
        return rankMappings;
    }
}
