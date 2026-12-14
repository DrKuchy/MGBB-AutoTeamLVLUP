package de.mgbb.autoteamlevelup;

import com.booksaw.betterTeams.Team;
import com.booksaw.betterTeams.TeamPlayer;
import com.booksaw.betterTeams.customEvents.LevelupTeamEvent;
import com.booksaw.betterTeams.customEvents.post.PostLevelupTeamEvent;
import com.booksaw.betterTeams.team.level.LevelManager;
import com.booksaw.betterTeams.team.level.TeamLevel;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AutoTeamLevelUp extends JavaPlugin {

    private final Map<UUID, Boolean> processingTeams = new ConcurrentHashMap<>();
    private BukkitTask checkTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (Bukkit.getPluginManager().getPlugin("BetterTeams") == null) {
            getLogger().severe("BetterTeams was not found. Disabling MGBB-AutoTeamLevelUp.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        long intervalSeconds = Math.max(1L, getConfig().getLong("check-interval-seconds", 30L));
        long startupDelaySeconds = Math.max(0L, getConfig().getLong("startup-delay-seconds", 10L));
        long intervalTicks = intervalSeconds * 20L;
        long startupDelayTicks = startupDelaySeconds * 20L;

        checkTask = Bukkit.getScheduler().runTaskTimer(
                this,
                this::checkAllTeams,
                startupDelayTicks,
                intervalTicks
        );

        getLogger().info("Enabled. Checking BetterTeams score for automatic level-ups every "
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
        if (!Bukkit.getPluginManager().isPluginEnabled("BetterTeams")) {
            return;
        }

        try {
            Map<UUID, Team> teams = Team.getTeamManager().getLoadedTeamListClone();
            for (Team team : teams.values()) {
                if (team == null || team.isDisbanded()) {
                    continue;
                }
                checkTeam(team);
            }
        } catch (Exception exception) {
            getLogger().severe("Could not check BetterTeams teams: " + exception.getMessage());
            exception.printStackTrace();
        }
    }

    private void checkTeam(Team team) {
        UUID teamId = team.getID();
        if (processingTeams.putIfAbsent(teamId, Boolean.TRUE) != null) {
            return;
        }

        try {
            int maxLevelUps = getConfig().getInt("max-level-ups-per-check", 20);
            int levelUps = 0;

            while (!team.isDisbanded()) {
                if (maxLevelUps > 0 && levelUps >= maxLevelUps) {
                    break;
                }

                TeamLevel nextLevel = LevelManager.getNextLevel(team.getLevel());
                if (nextLevel == null) {
                    break;
                }

                if (getConfig().getBoolean("require-score-cost", true) && !nextLevel.isScoreCost()) {
                    break;
                }

                if (!nextLevel.isScoreCost()) {
                    break;
                }

                double rawCost = nextLevel.getCostValue();
                if (!Double.isFinite(rawCost) || rawCost <= 0 || rawCost > Integer.MAX_VALUE) {
                    getLogger().warning("Invalid score price for BetterTeams level "
                            + nextLevel.getLevel() + " (team " + team.getName() + "). Skipping.");
                    break;
                }

                int cost = (int) rawCost;
                if (rawCost != cost || team.getScore() < cost) {
                    break;
                }

                int oldLevel = team.getLevel();
                int newLevel = nextLevel.getLevel();

                LevelupTeamEvent event = new LevelupTeamEvent(
                        team, oldLevel, newLevel, cost, true, null
                );
                Bukkit.getPluginManager().callEvent(event);

                if (event.isCancelled()) {
                    break;
                }

                cost = event.getCost();
                newLevel = event.getNewLevel();

                // Re-check the values after other plugins have had a chance to modify the event.
                if (cost <= 0 || newLevel <= oldLevel || team.getScore() < cost) {
                    getLogger().warning("A BetterTeams level-up event produced invalid values for team "
                            + team.getName() + ". Skipping.");
                    break;
                }

                if (!event.isScore()) {
                    getLogger().warning("A level-up listener changed the payment type for team "
                            + team.getName() + ". Automatic level-ups only spend team score.");
                    break;
                }

                team.setScore(team.getScore() - cost);
                team.setLevel(newLevel);

                Bukkit.getPluginManager().callEvent(new PostLevelupTeamEvent(
                        team, oldLevel, newLevel, cost, true, null
                ));

                broadcastLevelUp(team, newLevel);
                levelUps++;
            }
        } catch (Exception exception) {
            getLogger().severe("Automatic level-up failed for team " + team.getName()
                    + ": " + exception.getMessage());
            exception.printStackTrace();
        } finally {
            processingTeams.remove(teamId);
        }
    }

    private void broadcastLevelUp(Team team, int newLevel) {
        String template = getConfig().getString(
                "messages.level-up",
                "&aTeam &e%team% &ahas automatically reached level &e%level%&a!"
        );

        String message = ChatColor.translateAlternateColorCodes('&',
                template.replace("%team%", team.getName())
                        .replace("%level%", Integer.toString(newLevel)));

        for (TeamPlayer teamPlayer : team.getMembers().getClone()) {
            if (teamPlayer == null || teamPlayer.getPlayer() == null) {
                continue;
            }

            Player onlinePlayer = teamPlayer.getOnlinePlayer().orElse(null);
            if (onlinePlayer != null && onlinePlayer.isOnline()) {
                onlinePlayer.sendMessage(message);
            }
        }

        getLogger().info("Team " + team.getName() + " automatically reached level " + newLevel + ".");
    }
}
