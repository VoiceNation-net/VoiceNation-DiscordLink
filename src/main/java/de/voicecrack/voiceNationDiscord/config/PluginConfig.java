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
import java.util.LinkedHashMap;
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
    private final String verifiedRoleId;
    private final String inviteUrl;
    private final Map<String, String> rankMappings;
    private final Map<String, String> messages;

    private PluginConfig(Map<String, Object> values) {
        botToken = value(values, "bot-token", "YOUR_BOT_TOKEN");
        guildId = value(values, "guild-id", "YOUR_DISCORD_SERVER_ID");
        linkChannelId = value(values, "link-channel-id", "YOUR_LINK_CHANNEL_ID");
        chatChannelId = value(values, "chat-channel-id", "YOUR_CHAT_CHANNEL_ID");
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
        try (InputStream input = Files.newInputStream(configFile)) {
            Object loaded = yaml.load(input);
            if (!(loaded instanceof Map<?, ?> source)) {
                throw new IOException("config.yml must contain a YAML mapping");
            }
            Map<String, Object> values = new LinkedHashMap<>();
            source.forEach((key, value) -> {
                if (key instanceof String stringKey) {
                    values.put(stringKey, value);
                }
            });
            return new PluginConfig(values);
        }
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
