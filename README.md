# MGBB-AutoTeamLevelUp

A small Paper plugin that automatically ranks up BetterTeams teams when their shared **team score** reaches the score price configured for the next BetterTeams level.

## Compatibility

- Paper 26.3
- Java 25
- BetterTeams 5.1.9

## Behavior

- Reads team score, current level and next-level price through the BetterTeams API.
- Uses BetterTeams' configured level prices. Only prices ending in `s` (score) are eligible.
- Deducts the configured score price and updates the team level through the BetterTeams API.
- Fires BetterTeams' pre- and post-level-up events so other plugins and configured level commands can react.
- Supports multiple consecutive level-ups when the remaining score can pay for them.
- Does not spend team money.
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
