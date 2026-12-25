package de.voicecrack.voiceNationDiscord.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginConfigTest {
    @TempDir
    Path dataDirectory;

    @Test
    void addsMissingReportSettingsWithoutOverwritingExistingConfiguration() throws IOException {
        Path configFile = dataDirectory.resolve("config.yml");
        String original = """
                bot-token: "existing-token"
                guild-id: "123"
                link-channel-id: "456"
                chat-channel-id: "789"
                """;
        Files.writeString(configFile, original, StandardCharsets.UTF_8);

        PluginConfig config = PluginConfig.load(dataDirectory);

        assertEquals("existing-token", config.botToken());
        assertEquals("123", config.guildId());
        assertEquals("456", config.linkChannelId());
        assertEquals("789", config.chatChannelId());
        assertEquals("YOUR_REPORT_CHANNEL_ID", config.reportChannelId());
        assertEquals("", config.auditLogChannelId());
        assertEquals(List.of("DISCORD_ROLE_ID_STAFF"), config.staffRoleIds());

        String migrated = Files.readString(configFile, StandardCharsets.UTF_8);
        assertTrue(migrated.startsWith(original));
        assertTrue(migrated.contains("report-channel-id: \"YOUR_REPORT_CHANNEL_ID\""));
        assertTrue(migrated.contains("audit-log-channel-id: \"\""));
        assertTrue(migrated.contains("staff-role-ids:\n  - \"DISCORD_ROLE_ID_STAFF\""));

        PluginConfig.load(dataDirectory);
        String loadedAgain = Files.readString(configFile, StandardCharsets.UTF_8);
        assertEquals(migrated, loadedAgain);
    }

    @Test
    void preservesConfiguredReportSettings() throws IOException {
        Path configFile = dataDirectory.resolve("config.yml");
        String original = """
                bot-token: "existing-token"
                guild-id: "123"
                link-channel-id: "456"
                chat-channel-id: "789"
                report-channel-id: "321"
                audit-log-channel-id: "654"
                staff-role-ids:
                  - "654"
                  - "987"
                """;
        Files.writeString(configFile, original, StandardCharsets.UTF_8);

        PluginConfig config = PluginConfig.load(dataDirectory);

        assertEquals("321", config.reportChannelId());
        assertEquals("654", config.auditLogChannelId());
        assertEquals(List.of("654", "987"), config.staffRoleIds());
        assertEquals(original, Files.readString(configFile, StandardCharsets.UTF_8));
    }
}
