package de.voicecrack.voiceNationDiscord.discord;

import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.luckperms.RankSyncManager;
import de.voicecrack.voiceNationDiscord.utils.CodeCacheManager;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import org.slf4j.Logger;

import java.awt.Color;
import java.util.Optional;

public final class ModalListener extends ListenerAdapter {
    private final PluginConfig config;
    private final Database database;
    private final CodeCacheManager codeCache;
    private final RankSyncManager rankSync;
    private final Logger logger;

    public ModalListener(PluginConfig config, Database database, CodeCacheManager codeCache,
                        RankSyncManager rankSync, Logger logger) {
        this.config = config;
        this.database = database;
        this.codeCache = codeCache;
        this.rankSync = rankSync;
        this.logger = logger;
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        if (!event.getComponentId().equals(BotManager.LINK_BUTTON_ID)) {
            return;
        }
        if (event.getGuild() == null || !event.getGuild().getId().equals(config.guildId())) {
            event.reply("This account-linking action isn't available on this server.")
                    .setEphemeral(true).queue();
            return;
        }

        TextInput code = TextInput.create("code", "6-digit code", TextInputStyle.SHORT)
                .setPlaceholder("Example: A7K3MP")
                .setMinLength(6)
                .setMaxLength(6)
                .setRequired(true)
                .build();
        Modal modal = Modal.create("link_modal", "Link Minecraft account")
                .addComponents(ActionRow.of(code))
                .build();
        event.replyModal(modal).queue();
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (!event.getModalId().equals("link_modal")) {
            return;
        }
        if (event.getGuild() == null || !event.getGuild().getId().equals(config.guildId())) {
            event.reply("This account-linking action isn't available on this server.")
                    .setEphemeral(true).queue();
            return;
        }

        String code = Optional.ofNullable(event.getValue("code"))
                .map(value -> value.getAsString().trim())
                .orElse("");
        Optional<CodeCacheManager.LinkCode> cachedCode = codeCache.consume(code);
        if (cachedCode.isEmpty()) {
            event.reply(config.plainMessage("code-expired")).setEphemeral(true).queue();
            return;
        }

        CodeCacheManager.LinkCode linkCode = cachedCode.get();
        String discordId = event.getUser().getId();
        event.deferReply(true).queue(hook -> database
                .linkAccount(linkCode.playerId(), linkCode.playerName(), discordId)
                .whenComplete((linked, error) -> {
                    if (error != null) {
                        logger.error("Could not save Discord account link for Minecraft UUID {}.", linkCode.playerId(), error);
                        hook.editOriginal("We couldn't save the account link because of an internal error.").queue();
                        return;
                    }
                    if (!linked) {
                        hook.editOriginal(config.plainMessage("link-failed")).queue();
                        return;
                    }

                    Guild guild = event.getGuild();
                    Member member = event.getMember();
                    Role verifiedRole = config.verifiedRoleId().matches("\\d+")
                            ? guild.getRoleById(config.verifiedRoleId()) : null;
                    if (member == null || verifiedRole == null) {
                        logger.error("Could not assign verified role: member or configured role is unavailable.");
                        hook.editOriginal("Your account was linked, but we couldn't assign the verified role. "
                                + "Please contact the team.").queue();
                        rankSync.sync(linkCode.playerId());
                        return;
                    }
                    guild.addRoleToMember(member, verifiedRole).queue(
                            ignored -> {
                                rankSync.sync(linkCode.playerId());
                                hook.editOriginal(config.plainMessage("link-success")).queue();
                            },
                            failure -> {
                                logger.error("Could not assign verified role to Discord user {}.", discordId, failure);
                                rankSync.sync(linkCode.playerId());
                                hook.editOriginal("Your account was linked, but we couldn't assign the verified role. "
                                        + "Please contact the team.").queue();
                            });
                }));
    }
}
