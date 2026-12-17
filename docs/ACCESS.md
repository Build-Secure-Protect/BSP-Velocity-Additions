# Maintenance mode and the network whitelist

Task T32, decision D48. This replaces the VelocityWhitelist plugin, and every change takes effect at once, with no restart. The Staff Panel can switch it too, over Redis (contract in `docs/API.md`, "Redis: maintenance and the whitelist").

## What it does

- **Maintenance** (`/maintenance on`, or `/maintenance on 2h` with a time limit):
  - Players without bypass get 60 seconds' warning, a title and chat lines, then are disconnected with the maintenance screen.
  - Staff stay, and get one line saying when the others go.
  - New joins without bypass see the maintenance screen.
  - With a time limit, maintenance switches off by itself.
  - It stays on through a proxy restart.
  - `/maintenance off` during the warning calls it off.
- **The network whitelist** (`/netwhitelist on`): only the allow list, and players with bypass, can join. Players already online are not disconnected; use maintenance for that.
- **Who always gets in:** players on the allow list, and players with `bspva.access.bypass` in LuckPerms on the proxy.
  - A name added to the list learns its player's UUID at their first join. After that, only that player matches, even if they change their name, and a stranger who later takes the name does not.
- **Lockout:** 5 refused joins in 5 minutes block that IP and that name for 10 minutes. Players who are allowed in are never counted or blocked.
- **The server list** during maintenance shows "Maintenance" in red where the player count usually is, with "Down for maintenance" and the time left on hover. Your MOTD plugin's text is untouched.

## Commands

The console, or staff with `bspva.access.admin`:

| Command | Does |
|---|---|
| `/maintenance on` | maintenance on, no end |
| `/maintenance on 30m`, `2h`, `1h30m`, `1d` | maintenance on, switching off by itself after that time (at most 7 days) |
| `/maintenance off` | maintenance off |
| `/maintenance status` (or just `/maintenance`) | what is on, since when, until when, the allow list's size, how many are locked out |
| `/maintenance reload` | re-reads `access.toml` and the texts in `messages.toml` (`enabled` and `[redis]` need a restart) |
| `/netwhitelist on`, `off` | the whitelist on or off |
| `/netwhitelist add <name>`, `remove <name>` | the allow list |
| `/netwhitelist list` | who is on it |

`/bspmaintenance` works the same as `/maintenance`. Use it while VelocityWhitelist is still installed, in case that plugin also has a `/maintenance` command.

## Files

- **`access.toml`** (settings):
  - `enabled` (`false` until you switch it on);
  - the two permissions;
  - `startingAllowList`, used only the first time;
  - `warnSeconds`, `serverList` and `[lockout]`;
  - `[redis]` for the Staff Panel link.
- **`access-state.json`**: what is on, and the allow list. The plugin writes it; don't edit it while the proxy runs.
- **`messages.toml` `[access]`**: every text players and staff see, with looks 1B, 2B, 3A and 4A of `tools/preview/access_mockups.html`.

## Moving over from VelocityWhitelist

1. **Install the new jar** with VelocityWhitelist still installed, and restart. The log shows:
   ```
   Wrote the default plugins/bsp_velocity_additions/access.toml
   Access: off (enabled = false in access.toml); joins are not checked for maintenance or the whitelist
   ```
2. **Give your staff the permissions** in the proxy console, with your own group names:
   ```
   lpv group admin permission set bspva.access.bypass true
   lpv group admin permission set bspva.access.admin true
   ```
3. **Switch it on:** in `plugins/bsp_velocity_additions/access.toml`, set `enabled = true`, then restart. The log shows:
   ```
   Access: on; maintenance off, whitelist off, 2 on the allow list, bypass permission bspva.access.bypass, commands for bspva.access.admin
   Access: Staff Panel link on Redis …
   Access: listening on Redis … channel bsp_velocity_additions:access
   ```
   The allow list starts as `bspadmin` and `mrgregles`, copied from your VelocityWhitelist config.
4. **Test it** with the checklist in `docs/TESTING.md`, section 2026-12-17.
5. **Remove VelocityWhitelist:** delete its jar from `plugins/` and restart. Its `velocitywhitelist` folder can go too.

## Redis for the Staff Panel

- **The login:** the link uses the same Redis login as the Discord bot and the player reset unless `access.toml` `[redis]` says otherwise. The password is read only from the environment variable `BSP_ACCESS_REDIS_PASSWORD`, or else `BSP_REDIS_PASSWORD`, which the proxy already has.
- **If Redis refuses that user** for the new channels, one error line names what to allow. The user then needs SUBSCRIBE on `bsp_velocity_additions:access`, PUBLISH on `bsp_velocity_additions:access_state`, and SET on the key `bsp_velocity_additions:access_state`.
- **Turning the link off:** set `[redis] enabled = false`. The commands still work.
