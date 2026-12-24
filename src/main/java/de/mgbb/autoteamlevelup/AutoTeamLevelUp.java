package de.mgbb.autoteamlevelup;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class AutoTeamLevelUp extends JavaPlugin {

    private final Map<UUID, Boolean> processingTeams = new ConcurrentHashMap<>();
    /** Last problem reported per team, so a lasting problem is logged once instead of on every check. */
    private final Map<UUID, String> reportedProblems = new ConcurrentHashMap<>();
    private String reportedGlobalProblem;
    private BukkitTask checkTask;
    private ClassLoader betterTeamsClassLoader;

    @Override
    public void onEnable() {
        saveDefaultConfig();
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
        reportedProblems.clear();
        reportedGlobalProblem = null;
    }

    /** Logs a problem of one team only if it differs from the one reported last. */
    private boolean isNewProblem(UUID teamId, String problem) {
        return !problem.equals(reportedProblems.put(teamId, problem));
    }

    private void warnOnce(UUID teamId, String problem) {
        if (isNewProblem(teamId, problem)) getLogger().warning(problem);
    }

    /** Routine output of every check. Off by default, see "debug" in the config.yml. */
    private void debug(String message) {
        if (getConfig().getBoolean("debug", false)) getLogger().info(message);
    }

    private void checkAllTeams() {
        try {
            Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
            Object teamManager = invokeStatic(teamClass, "getTeamManager");
            Object loadedTeamsObject = invoke(teamManager, "getLoadedTeamListClone");
            if (!(loadedTeamsObject instanceof Map<?, ?> loadedTeams)) {
                reportGlobal("BetterTeams did not return its loaded team map.", null);
                return;
            }
            for (Object team : loadedTeams.values()) {
                if (team == null || Boolean.TRUE.equals(invoke(team, "isDisbanded"))) continue;
                checkTeam(team);
            }
            reportedGlobalProblem = null;
            reportedProblems.keySet().retainAll(loadedTeams.keySet());
        } catch (Exception exception) {
            reportGlobal("Could not check BetterTeams teams: " + exception, exception);
        }
    }

    private void reportGlobal(String problem, Exception exception) {
        if (problem.equals(reportedGlobalProblem)) return;
        reportedGlobalProblem = problem;
        getLogger().log(Level.SEVERE, problem, exception);
    }

    private void checkTeam(Object team) {
        UUID teamId;
        try {
            teamId = (UUID) invoke(team, "getID");
        } catch (Exception exception) {
            debug("Skipping team because its UUID could not be read: " + exception);
            return;
        }
        if (processingTeams.putIfAbsent(teamId, Boolean.TRUE) != null) return;

        try {
            int maxLevelUps = getConfig().getInt("max-level-ups-per-check", 20);
            int levelUps = 0;
            double remainingXp = ((Number) invoke(team, "getMoney")).doubleValue();
            if (!Double.isFinite(remainingXp) || remainingXp < 0) {
                warnOnce(teamId, "Invalid team XP balance for " + invoke(team, "getName") + ". Skipping.");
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

                int targetLevel = ((Number) invoke(nextLevel, "getLevel")).intValue();
                double configuredCost = getConfig().getDouble("level-costs." + targetLevel, -1.0D);
                if (!Double.isFinite(configuredCost) || configuredCost <= 0 || configuredCost > Integer.MAX_VALUE) {
                    warnOnce(teamId, "Missing or invalid configured XP price for level " + targetLevel
                            + " (team " + invoke(team, "getName") + "). Stopping.");
                    break;
                }
                double levelXpCost = configuredCost;

                // Check only the immediate next level. Never compare the balance
                // with a later level's price or jump directly to a target level.
                if (remainingXp + 0.000001D < levelXpCost) {
                    reportedProblems.remove(teamId); // nothing wrong, just not enough XP yet
                    debug("Team " + invoke(team, "getName") + " stays at level " + oldLevel
                            + ": next level costs " + levelXpCost + " XP; remaining: "
                            + remainingXp + " XP.");
                    break;
                }

                Object teamPlayer = getTeamOwner(team);
                if (teamPlayer == null) {
                    warnOnce(teamId, "Cannot rank up team " + invoke(team, "getName")
                            + ": no team owner entry was found.");
                    break;
                }

                if (!performConfiguredRankup(teamId, team, teamPlayer, oldLevel, targetLevel, (int) Math.round(levelXpCost))) break;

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
                reportedProblems.remove(teamId);
            }
        } catch (Exception exception) {
            String problem = "Automatic level-up failed for team " + teamId + ": " + exception;
            if (isNewProblem(teamId, problem)) getLogger().log(Level.SEVERE, problem, exception);
        } finally {
            processingTeams.remove(teamId);
        }
    }

    /**
     * Executes BetterTeams' normal level-up event lifecycle using this plugin's
     * configured per-level money/XP cost. This avoids BetterTeams' pre-event
     * balance check against a potentially different price in its own config.
     *
     * @return false if another plugin cancelled or invalidated the rank-up (already reported)
     */
    private boolean performConfiguredRankup(UUID teamId, Object team, Object teamPlayer, int oldLevel,
                                         int targetLevel, int configuredCost) throws Exception {
        Object offlinePlayer = invoke(teamPlayer, "getPlayer");
        Object commandSender = invoke(offlinePlayer, "getPlayer");

        Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
        Class<?> playerClass = Player.class;
        Class<?> preEventClass = loadBetterTeamsClass(
                "com.booksaw.betterTeams.customEvents.LevelupTeamEvent");
        Object preEvent = preEventClass
                .getConstructor(teamClass, int.class, int.class, int.class, boolean.class, playerClass)
                .newInstance(team, oldLevel, targetLevel, configuredCost, false, commandSender);

        Bukkit.getPluginManager().callEvent((org.bukkit.event.Event) preEvent);
        if (Boolean.TRUE.equals(invoke(preEvent, "isCancelled"))) {
            if (isNewProblem(teamId, "cancelled")) {
                getLogger().info("Rank-up for team " + invoke(team, "getName") + " was cancelled by an event listener.");
            }
            return false;
        }

        int finalLevel = ((Number) invoke(preEvent, "getNewLevel")).intValue();
        int finalCost = ((Number) invoke(preEvent, "getCost")).intValue();
        boolean scoreCost = Boolean.TRUE.equals(invoke(preEvent, "isScore"));
        double currentBalance = ((Number) invoke(team, "getMoney")).doubleValue();

        if (finalLevel != oldLevel + 1 || scoreCost || finalCost <= 0
                || !Double.isFinite(currentBalance) || currentBalance < finalCost) {
            warnOnce(teamId, "Blocked invalid BetterTeams level-up event for team "
                    + invoke(team, "getName") + ". Expected exactly level " + (oldLevel + 1)
                    + " with a payable money/XP cost.");
            return false;
        }

        invoke(team, "setMoney", new Class<?>[]{double.class}, currentBalance - finalCost);
        invoke(team, "setLevel", new Class<?>[]{int.class}, finalLevel);

        Class<?> postEventClass = loadBetterTeamsClass(
                "com.booksaw.betterTeams.customEvents.post.PostLevelupTeamEvent");
        Object postEvent = postEventClass
                .getConstructor(teamClass, int.class, int.class, int.class, boolean.class, playerClass)
                .newInstance(team, oldLevel, finalLevel, finalCost, false, commandSender);
        Bukkit.getPluginManager().callEvent((org.bukkit.event.Event) postEvent);
        return true;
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
