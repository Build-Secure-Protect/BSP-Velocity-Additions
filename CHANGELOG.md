# Changelog

All notable changes to BSP-Velocity Additions. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

## [0.4.0] - 2026-12-17

### Added
- **Maintenance mode and a network whitelist (task T32, decision D48), replacing the VelocityWhitelist plugin.** Every change takes effect at once, with no restart.
  - **Maintenance:** players without bypass get 60 seconds' warning (a title and chat lines), then are disconnected. Anyone joining sees the maintenance screen. Staff stay. `/maintenance on 2h` sets a time limit, after which it switches off by itself. It stays on through a proxy restart.
  - **Whitelist:** `/netwhitelist on` lets in only the allow list. Players already online are not disconnected.
  - **Who gets in:** anyone on the allow list, or with the permission `bspva.access.bypass`. A name on the list learns its player's UUID at their first join, so a name that later changes hands is not let in.
  - **Lockout:** 5 refused joins in 5 minutes block that IP and name for 10 minutes. Allowed players never count.
  - **Server list:** during maintenance, "Maintenance" shows in red where the player count usually is, with the reason on hover. The MOTD is untouched.
  - **Commands:** `/maintenance on [time] | off | status | reload` (alias `/bspmaintenance`) and `/netwhitelist on | off | add | remove | list`, for the console or `bspva.access.admin`.
  - **The Staff Panel** can switch all of this and read the state over Redis. The contract is in `docs/API.md`, "Redis: maintenance and the whitelist".
  - **Files:** `access.toml` (settings; `enabled = false` by default), `access-state.json` (what is switched on, written by the plugin), and `[access]` in `messages.toml`, with looks 1B, 2B, 3A and 4A of `tools/preview/access_mockups.html`. `/maintenance reload` re-reads the settings and texts.
  - **Setup:** `docs/ACCESS.md`.
  - **Not tested live** or with a game client. A local proxy was tested: the server list, and panel commands sent through a Redis stand-in, including the time limit.

## [0.3.4] - 2026-12-16

### Added
- **A public player count for the website (website request 21, decision D47).** `GET /status` answers `{"online": N, "max": M}`: the players on the network, without silent staff, and the proxy's `show-max-players`. Nothing else is shown: no names, servers or versions.
  - **Headers:** `Content-Type: application/json` and `Cache-Control: public, max-age=30`. CORS is allowed for the website's origins, with `OPTIONS` preflight answered. Any other method gets 405, any other path 404.
  - **Where:** on the plugin's small web server, the one behind the Fourthwall webhook (port 8765), which the webhook and the count now share. The webhook keeps its path, signature check and answers. With the count off, the store opens its own server exactly as before.
  - **Config:** `[status]` in `config.toml` (`enabled` off, `path` `/status`, `allowedOrigins`). It works with the store switched off.
  - **Public at** `https://status.buildsecureprotect.com/status` once its Cloudflare hostname is added (`docs/STATUS.md`).
  - **Audit before release (2026-12-16):** the answer is now worked out at most once every 5 s, since the endpoint is public, and its two server threads are shut down with the proxy.
  - **Not tested live.**

## [0.3.3] - 2026-11-27

### Fixed
- **A store that cannot start no longer disappears (bug B18).** One mistake in `store-rewards.toml` used to switch the whole store off with a single console line, so players saw "no such command" and orders were not taken in. When the store is switched on but cannot start (a broken `store-rewards.toml` or `store.toml`, missing secrets, unusable database settings):
  - it still stays off, so nothing is given wrongly;
  - `/store` answers "The store is not available right now";
  - `/storeadmin` tells staff why;
  - staff with `bsp.shop.admin` are told when they join the network.

  A broken `store.toml` no longer counts as switched off. New line `storeAdmin.storeOff` in `messages.toml`.

### Changed
- **`store-rewards.toml` mistakes are caught when it loads (B18):**
  - **Refused, with the fix named:** a command using `lpv` (it only exists on the proxy; game servers have `lp`), and a command using a player selector `@p`, `@a`, `@r`, `@s` or `@e` (from a game server's console they pick the wrong player; use `{player}`).
  - **Warned about, but kept:** items (`give`) with `requireOnline = false` (lost when the player is offline) or `safeToRetry = true` (given twice on a retry), and `addtemp … accumulate` with `safeToRetry = true` (time added twice).
  - `/storeadmin reload` reports how many warnings there were.

## [0.3.2] - 2026-11-24

### Added
- **BSP-Core's season reset reaches the proxy (decision D45; BSP-Core's SR2 and SR15):** when staff run `/bsp season reset`, the proxy disconnects every player on the network and forgets every player's last server in `last-servers.json`, so everyone's next join goes to the fallback server. BSP-Core also sends the players of each backend off; the proxy makes it network-wide at once. Discord links and store records are kept.
  - **The screen:** "Season N has begun! Everyone starts over. Log in again to get your fresh Shatter Totem." in gold, the same as BSP-Core's own kick (option A of `tools/preview/season_reset_kick_mockups.html`), where N is the season that is starting. BSP-Core sends it in the notice as `<resetNumber>|<season>` (request VA-C4). A BSP-Core too old to send it gets "A new season has begun! ..." (`seasonReset.kickNoNumber`).
  - **How:** the `[playerReset]` subscription to BSP-Core's Redis channel now also reads `season_reset` notices. A reset is applied once: the highest reset number applied is kept in `season-reset.json`, so a repeat or an older notice does nothing, across restarts too. A `season_reset` notice that cannot be read gets one warning line.
  - **Config:** `[seasonReset] enabled` (on; a `config.toml` without the section counts as on). Needs `[playerReset] enabled`. With `lastServer.enabled = false` players are still disconnected. The subscription now also starts when only the season reset has something to do.
  - **Known gap:** a season reset sent while the proxy or Redis is down never reaches the proxy, so players keep their last servers (each backend still runs its own reset and sends its players off).
  - **Fixed before release** (audit, 2026-11-24): a restart after a season reset could import VelocityRememberServer's old `locations.yml` into the now empty `last-servers.json` (the import now runs once, marked by `velocityrememberserver-imported` in the data folder); a server switch finishing between the forget and the disconnect was remembered (online sessions are now held, as for a player reset); a reset number older than the last applied was only an info line (now a warning); a notice with more `|` fields than expected was skipped (fields after the reset number and season are now ignored).
  - **Not tested live:** against a real Redis and BSP-Core.

## [0.3.1] - 2026-11-24

### Added
- **BSP-Core's player reset reaches the proxy (decision PR21):** when staff run `/bsp player reset <name> confirm` on any server, the proxy forgets that player's last server in `last-servers.json`, so their next join goes to the fallback server like a new player's. A player who is online at the time keeps playing, but nothing is recorded for that session until they leave the network. Their Discord link and store records are kept.
  - **How:** the proxy listens on BSP-Core's Redis channel (`bsp_core` by default) for `player_reset` notices. It forgets an entry only if the entry last changed before the reset, so a late or repeated notice never forgets a player who has joined a server since. Every other message there is ignored; a `player_reset` notice that cannot be read gets one warning line.
  - **Config:** `[playerReset]` in `config.toml`: `enabled` (on), `redisChannel` (must equal `storage.redis channel` in BSP-Core's server config), and `redisHost`, `redisPort` and `redisUser`, which take the `[discord]` values when left empty. A `config.toml` without the section works the same way. The password comes from `BSP_PLAYER_RESET_REDIS_PASSWORD`, else `BSP_REDIS_PASSWORD`. Needs `lastServer.enabled`. BSP-Core recommends limiting the Discord bot's Redis user to its own channel, so that user usually cannot read `bsp_core`; if Redis refuses the login or the subscription (`NOPERM`, `WRONGPASS`, `NOAUTH`), the log shows one error naming `[playerReset] redisUser`. The Discord bot now logs the same kind of refusal as an error naming `discord.redisUser`.
  - **Known gap:** a reset made while the proxy or Redis is down never reaches the proxy, so that player still returns to their last server.
  - **Fixed before release** (audit, 2026-11-24): a refused duplicate login ended the hold on a player reset while online; a player leaving at the moment of the reset could be held into their next session; a late notice could forget a player who had played since; a refused Redis user was logged as "not answering"; an origin server id containing `:` was misread.
  - **Not tested live:** against a real Redis and BSP-Core.

## [0.3.0] - 2026-11-20

### Added
- **The Fourthwall store (BSP-Server Shop request SH-R1, decisions D38 to D41):** off by default (`store.toml`, `enabled = false`).
  - **Receiver:** checks the signature of every webhook and stores it in the shared MariaDB `bsp_shop` database, answering at once. It listens on `0.0.0.0:8765` inside the proxy's container, which a Pterodactyl allocation publishes on mc-main's loopback for `cloudflared`.
  - **Processing:** orders, cancellations, email changes and memberships are handled on a worker thread. Only PENDING reward rows are written into `shop_rewards`, for BSP-Server Shop to deliver; replays and resyncs never write a second row.
  - **Commands:** `/store` (link, claim, status) and `/storeadmin` (lookup, assign, unlink, grant, resync, reload; permission `bsp.shop.admin`). Emails are always masked.
  - **Resync:** reads Fourthwall's API every 24 h.
  - **Config:** what each SKU and tier gives is in `store-rewards.toml`, checked when it loads.
  - **Secrets:** only from `BSP_FOURTHWALL_WEBHOOK_SECRET`, `BSP_FOURTHWALL_API_USERNAME`, `BSP_FOURTHWALL_API_PASSWORD` and `BSP_SHOP_DB_PASSWORD`.
  - **Libraries:** HikariCP 6.3.0 and the MariaDB driver 3.4.1 are shaded and relocated; the jar is about 14 MB.
  - **Docs:** `docs/STORE.md`.
  - **Matching products:** a product is found by its variant's SKU or, for Fourthwall's digital products (which have no SKU), by its slug (D42).
  - **`/storeadmin revoke [order]`:** takes an order back by hand after a refund or chargeback (T27, D43).
  - **Fixed before release:**
    - B7 to B15, from an audit;
    - B16, Fourthwall's compressed API answers;
    - B17, the connection pool's own stack traces in the console.
  - **Tested live on 2026-11-20:** the webhook through Cloudflare, capture, orders by name, by link, by claim and by staff assign, the resync, and the database-down retry.
  - **Not tested live:** memberships (not sold yet), cancellations (Fourthwall cannot cancel digital orders), and `/storeadmin revoke`.

## [0.2.1] - 2026-11-18

### Changed
- **The tab list keeps BSP-RankUp's names** (BSP-RankUp request RU-R3): a name a game server gives a player (RankUp's prefix image and suffix) is no longer replaced by the proxy's text prefix, and a player on another server shows with the name their own server gives them, so rank images and suffixes show for everyone on the network. Where a server gives no name (RankUp's prefix display off, or no RankUp), `tabList.entry` fills in as before. `/players` is unchanged. Untested on the live proxy.

### Fixed
- A rank changed by BSP-RankUp while the player is online showed in the tab list and `/players` only after a relog (bug B6). LuckPerms' API saves such a change without telling the other servers, so the proxy's LuckPerms kept the rank from login. The proxy now reloads each online player's rank from LuckPerms' storage every 30 s (`rankRefreshSeconds` under `[tabList]` in `config.toml`, 0 switches it off; a `config.toml` without the line uses 30). BSP-RankUp is asked to announce its changes too (request VA-RU1), which makes it near instant. Untested on the live proxy.
- The network tab list failed on the live proxy with `NoSuchMethodError: TabList.buildEntry(...)` every 3 seconds once two players were online (bug B3): the plugin called an 8-argument form that is in the newer Velocity API it compiles against but not in the proxy (git-91bdcebb-b467). It now uses the 7-argument form both have.
- The proxy console showed `chat.type.text` for every relayed chat line (bug B4); it now shows `<Name> message`. Players were never affected.

### Added
- **Chat history on joining the network** (task T25): a player joining the network gets the recent public chat from every server (the last 50 lines, none older than 30 minutes), between `─── Earlier chat ───` and `─── Now ───`, before the "joined the game" line. Old lines look exactly like live relayed chat (staff see the server tag). Nothing on a server switch, nothing when there is no recent chat. Kept in memory only; team and blocked chat never kept. `[chatHistory]` in `config.toml` (on), `chatHistory.header` and `footer` in `messages.toml`; files without them use the defaults. Replayed lines are server messages, so Minecraft's report button does not work on them. Untested on the live proxy.
- **Network kicks (BSP-Server Utilities request SU-VA2):** a game server can ask the proxy, on `bsp_server_utilities:proxy` over the player's own connection, to disconnect a player from the whole network with its reason, so Velocity never moves a kicked player to another server instead. Only game servers are listened to, never a client; unknown versions and kinds are ignored; nothing on the channel is ever passed on to a client, even with the kick switched off. One console line per kick: `[BSP-Spawn] kicked Steve: <reason>`. `[networkKick] enabled` in `config.toml` (on). Contract in `docs/API.md`. Untested on the live proxy and with Server Utilities.
- **`<server_tag>`, server images in chat (BSP-Server Utilities request SU-VA1):** a new placeholder beside `<server>` in `chat.relay`, `chat.relayStaff` and `players.staffServer`. It is the server's image from BSP-Server Utilities (key `bsp_server_utilities.server_image.<name in lower case>`, font `bsp_server_utilities:server_tags`, white so the image keeps its colours); a server with no image shows the grey `[BSP-Spawn]` text as before. Hovering it shows the new line `chat.serverTagHover` (default `<white><server>`). The bundled `chat.relayStaff` is now `<server_tag> <line>`. `<server>`, `chat.relay`, `players.staffServer`, the console line and Discord are unchanged. A `messages.toml` without a `relayStaff` line (any file written before shared chat existed) gets the new default straight away; one that has its own `relayStaff` line keeps it until you change it to `relayStaff = "<server_tag> <line>"`. `serverTagHover` comes from the bundled file until you add it. Untested with a real client.
- `tabList.rankRefreshSeconds` in `config.toml` (see Fixed, B6).
- `tools/check_proxy_api.sh`: checks, before a release, that the built jar calls no Velocity or Adventure method the network's proxy lacks.
- **JourneyMap world ids from the proxy:** every server gets its own JourneyMap map folder on the client. The proxy answers JourneyMap's request on `worldinfo:world_id` with the id of the server the player is on, never forwards it, drops any reply a server sends, and sends the id again 1.5 s after every server switch (only to clients that have asked, so clients without JourneyMap get nothing). Ids come from each server's velocity.toml name and never change; `[journeyMap.worldIds]` in `config.toml` can pin one. `debug` logs every message on the channel with its bytes; `debugAllChannels` logs the channels each client registers. Packet layout checked against JourneyMap 6.0.7. Untested with a real JourneyMap client.

## [0.2.0] - 2026-10-25

### Added
- **The BSP Discord bot (Herald, BSP-Core request VA-D1):** one bot login on the proxy, off by default (`[discord]` in `config.toml`). It reads BSP-Core's steal alerts from Redis (`bsp_core:discord`) and sends the totem's owner a direct message when their totem is being stolen and when the steal ends, and posts "A totem is being stolen on <server>" in one channel, naming nothing else. `/link CODE`, `/unlink name` (a name is always needed, so nobody unlinks everything by accident) and `/linkstatus` in the BSP Discord, answered so only the player sees it. The token comes only from `BSP_DISCORD_TOKEN` and the Redis password only from `BSP_REDIS_PASSWORD`; neither is ever in a file or the log. Only the Discord user id is kept beside each Minecraft account (`discord-links.json`), never logged or sent to the game servers. Discord's rate limits are honoured, at most three tries per message, failures logged once. Setup guide: `docs/DISCORD.md`. Untested against the real Discord.
- JDA 6.7.0 is shaded into the jar with its libraries relocated under `com.mrgregles.bsp_velocity_additions.shaded`; its voice parts (opus, Tink) are left out. The jar is now about 13 MB.

### Changed
- README: backends may be standard Forge 1.20.1 or Mohist; the plugin needs no change for either (the network moves to Forge on 2026-10-21).

## [0.1.0] - 2026-10-18

### Fixed
- Backends with a large mod list were reported as "not answering" (bug B1): Velocity cannot decode a modded server's status reply, so the status ping failed although the server was up. Reachability now comes from a plain TCP connection check, and a server with any player connected always counts as reachable. The failure reason is logged once per outage.
- Only one jar is built; the unshaded `-slim` jar is gone.

### Added
- **Shared chat:** every public chat line that BSP-Core sends on `bsp_core:proxy` (its `proxy.relayChat` switch) is forwarded to the players on every other server, as the speaker's server formatted it; staff with `bspva.players.servers` see a `[Server]` tag, everyone else sees the line unchanged. Lines also go to the proxy console. Bytes from a client on the channel are dropped.
- **Network tab list:** everyone on the network appears in everyone's tab list with their skin and ping; header, footer and the name format are MiniMessage lines in `messages.toml` (`<online>`, `<ping>`, `<prefix>` from LuckPerms-Velocity when present, `<staff>` for `bspva.tab.staff`). No server is shown. Replaces Velocitab.
- **`/players` (alias `/online`):** names only for everyone; grouped by server with counts for the console and `bspva.players.servers`.
- **Network join and leave lines:** one line to everyone when a player lands on their first backend, one when they disconnect from the proxy, never anything when they switch servers (by design, so players cannot track each other). Players with `bspva.joinleave.silent` print nothing. Wording in `messages.toml` (MiniMessage), merged over the bundled defaults.
- **Last server:** a player who leaves the network is sent back to the server they were on. If that server is offline, no longer exists or is in `lastServer.ignoredServers`, they go to spawn instead: `lastServer.fallbackServer` when set, otherwise the first server of velocity.toml's `try` list that answers a ping. A first connection that still fails is redirected to spawn instead of disconnecting the player. Servers are pinged every `lastServer.pingSeconds` (10) seconds.
- One-time import of VelocityRememberServer's `plugins/velocityrememberserver/locations.yml` when the plugin's own store is empty.
- `plugins/bsp_velocity_additions/config.toml`, created from a commented template on first start, and `last-servers.json`, the plugin's store.
- Project skeleton: Velocity 3.4.0-SNAPSHOT plugin `bsp_velocity_additions`, Gradle 8.8 build with a shaded jar, JUnit 5 and Mockito test rig, generated `BuildConstants`.
