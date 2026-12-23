package de.voicecrack.voiceNationDiscord.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

public final class InGameMessageFormatter {
    private static final Component PREFIX = MiniMessage.miniMessage()
            .deserialize("<bold>VoiceNation</bold> <#E03CE0>»</#E03CE0> ");

    private InGameMessageFormatter() {
    }

    public static Component withPrefix(Component message) {
        return PREFIX.append(message);
    }
}
