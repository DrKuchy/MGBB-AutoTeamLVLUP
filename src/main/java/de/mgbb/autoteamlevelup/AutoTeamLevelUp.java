package de.mgbb.autoteamlevelup;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AutoTeamLevelUp extends JavaPlugin {

    private final Map<UUID, Boolean> processingTeams = new ConcurrentHashMap<>();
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

        checkTask = Bukkit.getScheduler().runTaskTimer(
                this,
                this::checkAllTeams,
                startupDelaySeconds * 20L,
                intervalSeconds * 20L
        );

        getLogger().info("Enabled. Checking BetterTeams team money (used as XP) every "
                + intervalSeconds + " seconds.");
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
                if (team == null || Boolean.TRUE.equals(invoke(team, "isDisbanded"))) {
                    continue;
                }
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
            getLogger().warning("Skipping a BetterTeams entry because its UUID could not be read: "
                    + exception.getMessage());
            return;
        }

        if (processingTeams.putIfAbsent(teamId, Boolean.TRUE) != null) {
            return;
        }

        try {
            int maxLevelUps = getConfig().getInt("max-level-ups-per-check", 20);
            int levelUps = 0;

            while (!Boolean.TRUE.equals(invoke(team, "isDisbanded"))) {
                if (maxLevelUps > 0 && levelUps >= maxLevelUps) {
                    break;
                }

                Class<?> levelManagerClass = loadBetterTeamsClass(
                        "com.booksaw.betterTeams.team.level.LevelManager"
                );
                int currentLevel = ((Number) invoke(team, "getLevel")).intValue();
                Object nextLevel = invokeStatic(levelManagerClass, "getNextLevel",
                        new Class<?>[]{int.class}, currentLevel);

                if (nextLevel == null) {
                    break;
                }

                // Match BetterTeams' own RankupCommand: score-priced levels use score;
                // every non-score price is paid from the team's money balance.
                boolean scoreCost = (Boolean) invoke(nextLevel, "isScoreCost");
                if (scoreCost) {
                    break;
                }

                double rawCost = ((Number) invoke(nextLevel, "getCostValue")).doubleValue();
                if (!Double.isFinite(rawCost) || rawCost <= 0
                        || rawCost > Integer.MAX_VALUE || rawCost != Math.rint(rawCost)) {
                    getLogger().warning("Invalid or non-integer money/XP price for next level of team "
                            + invoke(team, "getName") + ". Skipping.");
                    break;
                }

                int cost = (int) rawCost;
                double money = ((Number) invoke(team, "getMoney")).doubleValue();
                if (!Double.isFinite(money) || money + 0.000001D < cost) {
                    break;
                }

                int newLevel = ((Number) invoke(nextLevel, "getLevel")).intValue();
                Object preEvent = createLevelUpEvent(team, currentLevel, newLevel, cost, false);
                Bukkit.getPluginManager().callEvent((Event) preEvent);

                if ((Boolean) invoke(preEvent, "isCancelled")) {
                    break;
                }

                cost = ((Number) invoke(preEvent, "getCost")).intValue();
                newLevel = ((Number) invoke(preEvent, "getNewLevel")).intValue();
                boolean eventUsesScore = (Boolean) invoke(preEvent, "isScore");

                // Respect modifications made by other plugins listening to BetterTeams' pre-event.
                double currentMoney = ((Number) invoke(team, "getMoney")).doubleValue();
                if (eventUsesScore || cost <= 0 || newLevel <= currentLevel
                        || !Double.isFinite(currentMoney) || currentMoney + 0.000001D < cost) {
                    getLogger().warning("A BetterTeams level-up listener returned invalid values for team "
                            + invoke(team, "getName") + ". Skipping.");
                    break;
                }

                invoke(team, "setMoney", new Class<?>[]{double.class}, currentMoney - cost);
                invoke(team, "setLevel", new Class<?>[]{int.class}, newLevel);

                Object postEvent = createPostLevelUpEvent(team, currentLevel, newLevel, cost, false);
                Bukkit.getPluginManager().callEvent((Event) postEvent);

                broadcastLevelUp(team, newLevel, cost);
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

    private Object createLevelUpEvent(Object team, int currentLevel, int newLevel, int cost,
                                      boolean scoreCost) throws Exception {
        Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
        Class<?> eventClass = loadBetterTeamsClass("com.booksaw.betterTeams.customEvents.LevelupTeamEvent");
        Constructor<?> constructor = eventClass.getConstructor(
                teamClass, int.class, int.class, int.class, boolean.class, Player.class
        );
        return constructor.newInstance(team, currentLevel, newLevel, cost, scoreCost, null);
    }

    private Object createPostLevelUpEvent(Object team, int currentLevel, int newLevel, int cost,
                                          boolean scoreCost) throws Exception {
        Class<?> teamClass = loadBetterTeamsClass("com.booksaw.betterTeams.Team");
        Class<?> eventClass = loadBetterTeamsClass(
                "com.booksaw.betterTeams.customEvents.post.PostLevelupTeamEvent"
        );
        Constructor<?> constructor = eventClass.getConstructor(
                teamClass, int.class, int.class, int.class, boolean.class, Player.class
        );
        return constructor.newInstance(team, currentLevel, newLevel, cost, scoreCost, null);
    }

    private void broadcastLevelUp(Object team, int newLevel, int cost) throws Exception {
        String template = getConfig().getString(
                "messages.level-up",
                "&aTeam &e%team% &ahas automatically reached level &e%level%&a!"
        );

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
        Method method = type.getMethod(methodName, parameterTypes);
        return method.invoke(null, arguments);
    }

    private Object invoke(Object target, String methodName) throws Exception {
        return invoke(target, methodName, new Class<?>[0]);
    }

    private Object invoke(Object target, String methodName, Class<?>[] parameterTypes,
                          Object... arguments) throws Exception {
        Method method = target.getClass().getMethod(methodName, parameterTypes);
        return method.invoke(target, arguments);
    }
}
