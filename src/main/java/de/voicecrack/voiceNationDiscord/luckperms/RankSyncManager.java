package de.voicecrack.voiceNationDiscord.luckperms;

import de.voicecrack.voiceNationDiscord.config.PluginConfig;
import de.voicecrack.voiceNationDiscord.database.Database;
import de.voicecrack.voiceNationDiscord.database.LinkedAccount;
import de.voicecrack.voiceNationDiscord.discord.BotManager;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Role;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import org.slf4j.Logger;

import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class RankSyncManager {
    private final PluginConfig config;
    private final Database database;
    private final BotManager botManager;
    private final LuckPerms luckPerms;
    private final Logger logger;

    public RankSyncManager(PluginConfig config, Database database, BotManager botManager,
                          LuckPerms luckPerms, Logger logger) {
        this.config = config;
        this.database = database;
        this.botManager = botManager;
        this.luckPerms = luckPerms;
        this.logger = logger;
    }

    public void sync(UUID minecraftUuid) {
        luckPerms.getUserManager().loadUser(minecraftUuid).whenComplete((user, error) -> {
            if (error != null) {
                logger.error("Could not load LuckPerms user {} for Discord rank sync.", minecraftUuid, error);
                return;
            }
            sync(user);
        });
    }

    public void sync(User user) {
        QueryOptions queryOptions = luckPerms.getContextManager().getQueryOptions(user)
                .orElseGet(() -> luckPerms.getContextManager().getStaticQueryOptions());
        Set<String> groups = user.getInheritedGroups(queryOptions).stream()
                .map(Group::getName)
                .collect(Collectors.toUnmodifiableSet());
        database.findByUuid(user.getUniqueId()).whenComplete((account, error) -> {
            if (error != null) {
                logger.error("Could not find linked account for LuckPerms user {}.", user.getUniqueId(), error);
                return;
            }
            account.ifPresent(linked -> applyRoles(linked, groups));
        });
    }

    private void applyRoles(LinkedAccount account, Set<String> groups) {
        JDA jda = botManager.jda();
        if (jda == null || jda.getStatus() == JDA.Status.SHUTDOWN
                || !config.guildId().matches("\\d+")) {
            return;
        }
        if (jda.getStatus() != JDA.Status.CONNECTED) {
            if (!botManager.readyFuture().isDone()) {
                botManager.readyFuture().thenRun(() -> applyRoles(account, groups));
            }
            return;
        }
        Guild guild = jda.getGuildById(config.guildId());
        if (guild == null) {
            logger.warn("Cannot synchronize Discord roles: configured guild {} is unavailable.", config.guildId());
            return;
        }

        Set<String> desiredRoleIds = new LinkedHashSet<>();
        config.rankMappings().forEach((groupName, roleId) -> {
            if (groups.stream().anyMatch(group -> group.equalsIgnoreCase(groupName))
                    && roleId.matches("\\d+")) {
                desiredRoleIds.add(roleId);
            }
        });

        Set<String> mappedRoleIds = config.rankMappings().values().stream()
                .filter(roleId -> roleId.matches("\\d+"))
                .filter(roleId -> !roleId.equals(config.verifiedRoleId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Role verifiedRole = config.verifiedRoleId().matches("\\d+")
                ? guild.getRoleById(config.verifiedRoleId()) : null;
        if (verifiedRole == null) {
            logger.warn("Configured verified role {} is unavailable for role synchronization.",
                    config.verifiedRoleId());
        }

        guild.retrieveMemberById(account.discordId()).submit().whenComplete((member, error) -> {
            if (error != null) {
                logger.warn("Could not retrieve Discord member {} for rank synchronization.",
                        account.discordId(), error);
                return;
            }
            Set<String> currentRoleIds = member.getRoles().stream()
                    .map(Role::getId)
                    .collect(Collectors.toCollection(HashSet::new));
            RoleChanges changes = calculateRoleChanges(currentRoleIds, mappedRoleIds, desiredRoleIds,
                    verifiedRole == null ? null : verifiedRole.getId());
            Set<Role> rolesToAdd = changes.toAdd().stream()
                    .map(guild::getRoleById)
                    .filter(role -> role != null)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            Set<Role> rolesToRemove = changes.toRemove().stream()
                    .map(guild::getRoleById)
                    .filter(role -> role != null)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (rolesToAdd.isEmpty() && rolesToRemove.isEmpty()) {
                return;
            }
            guild.modifyMemberRoles(member, rolesToAdd, rolesToRemove).queue(
                    ignored -> { },
                    failure -> logger.warn("Could not synchronize Discord roles for {}.", account.discordId(), failure));
        });
    }

    static RoleChanges calculateRoleChanges(Set<String> currentRoleIds, Set<String> mappedRoleIds,
                                            Set<String> desiredRoleIds, String verifiedRoleId) {
        Set<String> toAdd = new LinkedHashSet<>(desiredRoleIds);
        toAdd.removeAll(currentRoleIds);
        if (verifiedRoleId != null && !currentRoleIds.contains(verifiedRoleId)) {
            toAdd.add(verifiedRoleId);
        }

        Set<String> toRemove = new LinkedHashSet<>(mappedRoleIds);
        toRemove.removeAll(desiredRoleIds);
        toRemove.retainAll(currentRoleIds);
        if (verifiedRoleId != null) {
            toRemove.remove(verifiedRoleId);
        }
        return new RoleChanges(Set.copyOf(toAdd), Set.copyOf(toRemove));
    }

    record RoleChanges(Set<String> toAdd, Set<String> toRemove) {
    }
}
