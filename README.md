# MGBB-AutoTeamLevelUp

A Paper plugin that automatically ranks up BetterTeams teams using their shared **team money balance** as XP.

## Compatibility

- Paper 26.3
- Java 25
- BetterTeams 5.1.9

## Behavior

- Checks each loaded BetterTeams team every 30 seconds by default.
- Checks only the price of the team's immediate next level.
- Uses the per-level prices in this plugin's `config.yml`; the target-level keys map to individual upgrades (for example, `"2"` is Level 1 → 2).
- Deducts the configured amount from team money and updates the level through BetterTeams' level-up event lifecycle.
- Fires BetterTeams' pre- and post-level-up events so other plugins can cancel or react to upgrades.
- Re-reads the remaining balance after every upgrade before considering the following level.
- Never skips levels or treats prices as cumulative thresholds.
- Stops if the next individual level price cannot be paid.
- Logs only real level-ups. A lasting problem (missing price, no owner, cancelled by another plugin) is logged once, not on every check. `debug: true` brings back the output of every check.
- `max-level-ups-per-check` limits how many upgrades one team can receive in a single check.

## XP price configuration

Edit `plugins/MGBB-AutoTeamLevelUp/config.yml`:

```yaml
level-costs:
  "2": 1440
  "3": 2160
  "4": 2880
  "5": 4600
  "6": 5520
  "7": 7840
  "8": 8960
  "9": 10080
  "10": 13600
  "11": 14960
  "12": 16320
  "13": 17680
  "14": 22400
  "15": 24000
  "16": 25600
  "17": 31280
  "18": 33120
  "19": 34960
  "20": 41600
```

The key is the **target level**, and the value is the XP/money cost for that one upgrade. These prices are independent of BetterTeams' own price strings. Changes take effect after a server restart.

## Build

GitHub Actions builds the project automatically on pushes to `main`.

Open **Actions → Build plugin → latest successful run → Artifacts** and download `MGBB-AutoTeamLevelUp`. The artifact contains `MGBB-AutoTeamLevelUp.jar`.

## Installation

1. Keep BetterTeams installed.
2. Put `MGBB-AutoTeamLevelUp.jar` in the server's `plugins` directory.
3. Restart the server.
4. Adjust `plugins/MGBB-AutoTeamLevelUp/config.yml` if required.
