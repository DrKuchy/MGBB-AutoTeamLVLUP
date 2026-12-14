package de.mgbb.autoteamlevelup;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AutoTeamLevelUp extends JavaPlugin implements org.bukkit.event.Listener {

    private final Map<UUID, Boolean> processingTeams = new ConcurrentHashMap<>();
    private final ThreadLocal<UUID> activeAutomaticRankup = new ThreadLocal<>();
    private BukkitTask checkTask;
    private ClassLoader betterTeamsClassLoader;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        Plugin betterTeams = Bukkit.getPluginManager().getPlugin("BetterTeams");
        if (betterTeams == null || !betterTeams.isEnabled()) {
            getLogger().severe("BetterTeams was not found or is disabled. Disabling MGBB-AutoTeamLevelUp.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        betterTeamsClassLoader = betterTeams.getClass().getClassLoader();
        long intervalSeconds = Math.max(1L, getConfig().getLong("check-interval-seconds", 30L));
        long startupDelaySeconds = Math.max(0L, getConfig().getLong("startup-delay-seconds", 10L));
        checkTask = Bukkit.getScheduler().runTaskTimer(this, this::checkAllTeams,
                startupDelaySeconds * 20L, intervalSeconds * 20L);
        getLogger().info("Enabled. Checking BetterTeams team money (used as XP) every "
                + intervalSeconds + " seconds. XP prices are paid separately for every level.");
    }

    @Override
    public void onDisable() {
        if (checkTask != null) {
            checkTask.cancel();
            checkTask = null;
        }
        processingTeams.clear();
    }

    private void checkAllTeams() {
        try {
            Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
            Object teamManager = invokeStatic(teamClass, "getTeamManager");
            Object loadedTeamsObject = invoke(teamManager, "getLoadedTeamListClone");
            if (!(loadedTeamsObject instanceof Map<?, ?> loadedTeams)) {
                getLogger().warning("BetterTeams did not return its loaded team map.");
                return;
            }
            for (Object team : loadedTeams.values()) {
                if (team == null || Boolean.TRUE.equals(invoke(team, "isDisbanded"))) continue;
                checkTeam(team);
            }
        } catch (Exception exception) {
            getLogger().severe("Could not check BetterTeams teams: " + exception.getMessage());
            exception.printStackTrace();
        }
    }

    private void checkTeam(Object team) {
        UUID teamId;
        try {
            teamId = (UUID) invoke(team, "getID");
        } catch (Exception exception) {
            getLogger().warning("Skipping team because its UUID could not be read: " + exception.getMessage());
            return;
        }
        if (processingTeams.putIfAbsent(teamId, Boolean.TRUE) != null) return;

        try {
            int maxLevelUps = getConfig().getInt("max-level-ups-per-check", 20);
            int levelUps = 0;
            double remainingXp = ((Number) invoke(team, "getMoney")).doubleValue();
            if (!Double.isFinite(remainingXp) || remainingXp < 0) {
                getLogger().warning("Invalid team XP balance for " + invoke(team, "getName") + ". Skipping.");
                return;
            }

            while (!Boolean.TRUE.equals(invoke(team, "isDisbanded"))) {
                if (maxLevelUps > 0 && levelUps >= maxLevelUps) break;

                int oldLevel = ((Number) invoke(team, "getLevel")).intValue();
                Class<?> levelManagerClass = loadBetterTeamsClass(
                        "com.booksaw.betterTeams.team.level.LevelManager");
                Object nextLevel = invokeStatic(levelManagerClass, "getNextLevel",
                        new Class<?>[]{int.class}, oldLevel);
                if (nextLevel == null) break;

                if ((Boolean) invoke(nextLevel, "isScoreCost")) break;
                int targetLevel = ((Number) invoke(nextLevel, "getLevel")).intValue();
                double configuredCost = getConfig().getDouble("level-costs." + targetLevel, -1.0D);
                if (!Double.isFinite(configuredCost) || configuredCost <= 0 || configuredCost > Integer.MAX_VALUE) {
                    getLogger().warning("Missing or invalid configured XP price for level " + targetLevel
                            + " (team " + invoke(team, "getName") + "). Stopping.");
                    break;
                }
                double levelXpCost = configuredCost;
                if (!Double.isFinite(levelXpCost) || levelXpCost <= 0) {
                    getLogger().warning("Invalid XP price for level " + (oldLevel + 1)
                            + " of team " + invoke(team, "getName") + ". Stopping.");
                    break;
                }

                // Check only the immediate next level. Never compare the balance
                // with a later level's price or jump directly to a target level.
                if (remainingXp + 0.000001D < levelXpCost) {
                    getLogger().info("Team " + invoke(team, "getName") + " stays at level " + oldLevel
                            + ": next level costs " + levelXpCost + " XP; remaining: "
                            + remainingXp + " XP.");
                    break;
                }

                Object teamPlayer = getTeamOwner(team);
                if (teamPlayer == null) {
                    getLogger().warning("Cannot rank up team " + invoke(team, "getName")
                            + ": no team owner entry was found.");
                    break;
                }

                Class<?> rankupClass = loadBetterTeamsClass(
                        "com.booksaw.betterTeams.commands.team.RankupCommand");
                Object rankupCommand = rankupClass.getConstructor().newInstance();
                Class<?> teamPlayerClass = loadBetterTeamsClass("com.booksaw.betterTeams.TeamPlayer");
                Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
                activeAutomaticRankup.set(teamId);
                try {
                    invoke(rankupCommand, "onCommand",
                            new Class<?>[]{teamPlayerClass, String.class, String[].class, teamClass},
                            teamPlayer, "team", new String[0], team);
                } finally {
                    activeAutomaticRankup.remove();
                }

                int newLevel = ((Number) invoke(team, "getLevel")).intValue();
                double newBalance = ((Number) invoke(team, "getMoney")).doubleValue();

                // Fail closed: exactly one level must be gained and XP must
                // actually have been deducted before considering another level.
                if (newLevel != oldLevel + 1) {
                    getLogger().warning("Rank-up for " + invoke(team, "getName")
                            + " did not advance exactly one level (was " + oldLevel
                            + ", now " + newLevel + "). Stopping.");
                    break;
                }
                if (!Double.isFinite(newBalance) || newBalance < 0 || newBalance >= remainingXp) {
                    getLogger().severe("Rank-up for " + invoke(team, "getName")
                            + " advanced to level " + newLevel
                            + " without a valid XP deduction. Stopping further rank-ups.");
                    break;
                }

                int actualCost = (int) Math.round(remainingXp - newBalance);
                broadcastLevelUp(team, newLevel, actualCost);
                remainingXp = newBalance;
                levelUps++;
            }
        } catch (Exception exception) {
            try {
                getLogger().severe("Automatic level-up failed for team " + invoke(team, "getName")
                        + ": " + exception.getMessage());
            } catch (Exception ignored) {
                getLogger().severe("Automatic level-up failed: " + exception.getMessage());
            }
            exception.printStackTrace();
        } finally {
            processingTeams.remove(teamId);
        }
    }

    /**
     * Overrides BetterTeams' rank-up event price with this plugin's configurable
     * per-level XP price. BetterTeams then performs the actual money deduction,
     * level update, and post-level-up event as usual.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBetterTeamsLevelUp(org.bukkit.event.Event event) {
        if (!event.getClass().getName().equals("com.booksaw.betterTeams.customEvents.LevelupTeamEvent")) {
            return;
        }
        UUID expectedTeamId = activeAutomaticRankup.get();
        if (expectedTeamId == null) return;
        try {
            Object eventTeam = event.getClass().getMethod("getTeam").invoke(event);
            UUID eventTeamId = (UUID) eventTeam.getClass().getMethod("getID").invoke(eventTeam);
            if (!expectedTeamId.equals(eventTeamId)) return;
            int targetLevel = ((Number) event.getClass().getMethod("getNewLevel").invoke(event)).intValue();
            double configuredCost = getConfig().getDouble("level-costs." + targetLevel, -1.0D);
            if (!Double.isFinite(configuredCost) || configuredCost <= 0 || configuredCost > Integer.MAX_VALUE) {
                getLogger().warning("Blocked BetterTeams rank-up because level-costs." + targetLevel
                        + " is missing or invalid in config.yml.");
                event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
                return;
            }
            event.getClass().getMethod("setCost", int.class).invoke(event, (int) Math.round(configuredCost));
            event.getClass().getMethod("setScore", boolean.class).invoke(event, false);
        } catch (NoSuchMethodException ignored) {
            // Not a BetterTeams LevelupTeamEvent or API shape differs; leave unrelated events untouched.
        } catch (Exception exception) {
            getLogger().severe("Could not apply configured rank-up XP cost: " + exception.getMessage());
            try {
                event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
            } catch (Exception ignored) {
                // Fail closed where the BetterTeams event exposes cancellation.
            }
        }
    }

    private Object getTeamOwner(Object team) throws Exception {
        Object members = invoke(team, "getMembers");
        Object memberList = invoke(members, "getClone");
        if (!(memberList instanceof Iterable<?> iterable)) return null;
        Class<?> playerRankClass = loadBetterTeamsClass("com.booksaw.betterTeams.PlayerRank");
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object ownerRank = Enum.valueOf((Class<? extends Enum>) playerRankClass.asSubclass(Enum.class), "OWNER");
        for (Object member : iterable) {
            if (ownerRank.equals(invoke(member, "getRank"))) return member;
        }
        return null;
    }

    private void broadcastLevelUp(Object team, int newLevel, int cost) throws Exception {
        String template = getConfig().getString("messages.level-up",
                "&aTeam &e%team% &ahas automatically reached level &e%level%&a!");
        String teamName = String.valueOf(invoke(team, "getName"));
        String message = ChatColor.translateAlternateColorCodes('&',
                template.replace("%team%", teamName)
                        .replace("%level%", Integer.toString(newLevel))
                        .replace("%cost%", Integer.toString(cost)));
        Object members = invoke(team, "getMembers");
        Object memberList = invoke(members, "getClone");
        if (memberList instanceof Iterable<?> iterable) {
            for (Object member : iterable) {
                Object onlineResult = invoke(member, "getOnlinePlayer");
                if (onlineResult instanceof Optional<?> optional && optional.isPresent()
                        && optional.get() instanceof Player player) {
                    player.sendMessage(message);
                }
            }
        }
        getLogger().info("Team " + teamName + " automatically reached level " + newLevel
                + " (deducted " + cost + " money/XP).");
    }

    private Class<?> loadBetterTeamsClass(String name) throws ClassNotFoundException {
        return Class.forName(name, true, betterTeamsClassLoader);
    }

    private Object invokeStatic(Class<?> type, String methodName) throws Exception {
        return invokeStatic(type, methodName, new Class<?>[0]);
    }

    private Object invokeStatic(Class<?> type, String methodName, Class<?>[] parameterTypes,
                                Object... arguments) throws Exception {
        return type.getMethod(methodName, parameterTypes).invoke(null, arguments);
    }

    private Object invoke(Object target, String methodName) throws Exception {
        return invoke(target, methodName, new Class<?>[0]);
    }

    private Object invoke(Object target, String methodName, Class<?>[] parameterTypes,
                          Object... arguments) throws Exception {
        return target.getClass().getMethod(methodName, parameterTypes).invoke(target, arguments);
    }
}
