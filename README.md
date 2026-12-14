# MGBB-AutoTeamLevelUp

A Paper plugin that automatically ranks up BetterTeams teams when their shared **team money balance** reaches the money price configured for the next BetterTeams level. On MGBB, this balance is used as the team's XP pool.

## Compatibility

- Paper 26.3
- Java 25
- BetterTeams API verified against 5.1.9

## Behavior

- Reads each loaded team's current level and money balance through BetterTeams.
- Uses the next-level price configured in BetterTeams. Only prices ending in `m` (money) are eligible; score-priced levels are ignored.
- Deducts the configured amount from the team's money balance using BetterTeams' `getMoney()` / `setMoney(double)` API.
- Updates the team level through BetterTeams.
- Fires BetterTeams' pre- and post-level-up events with the payment type set to money, so other plugins can react or cancel the upgrade.
- Supports multiple consecutive level-ups when the remaining money/XP can pay for them.
- Checks loaded teams every 30 seconds by default.

## Build

GitHub Actions builds the project automatically on pushes to `main`.

Open **Actions → Build plugin → latest successful run → Artifacts** and download `MGBB-AutoTeamLevelUp`. The artifact contains `MGBB-AutoTeamLevelUp.jar`.

## Installation

1. Keep BetterTeams installed.
2. Put `MGBB-AutoTeamLevelUp.jar` in the server's `plugins` directory.
3. Restart the server.
4. Adjust `plugins/MGBB-AutoTeamLevelUp/config.yml` if required.

The plugin does not modify BetterTeams' configuration or database directly.
