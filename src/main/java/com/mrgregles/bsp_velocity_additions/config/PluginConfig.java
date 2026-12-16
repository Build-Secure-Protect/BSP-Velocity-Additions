package com.mrgregles.bsp_velocity_additions.config;

import com.moandjiezana.toml.Toml;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The plugin's settings, read from {@code config.toml} in the data folder. A missing file is created from the
 * bundled template, so the comments in the file are the documentation. Missing keys take their defaults.
 */
public record PluginConfig(LastServer lastServer, JoinLeave joinLeave, TabList tabList, Players players, Chat chat,
                           Discord discord, JourneyMap journeyMap, NetworkKick networkKick, ChatHistory chatHistory,
                           PlayerReset playerReset, SeasonReset seasonReset, Status status) {

    public static final String FILE_NAME = "config.toml";

    /** Settings for the "last server" feature. Server names are compared case-insensitively. */
    public record LastServer(boolean enabled, Set<String> ignoredServers, String fallbackServer, int pingSeconds,
                             boolean importVelocityRememberServer) {

        public static final LastServer DEFAULTS = new LastServer(true, Set.of(), "", 10, true);

        public boolean isIgnored(String serverName) {
            return ignoredServers.contains(serverName.toLowerCase(Locale.ROOT));
        }

        public boolean hasFallbackServer() {
            return !fallbackServer.isBlank();
        }
    }

    /**
     * Settings for the network join and leave lines (feature 4, decisions D7, D14, D15). There is deliberately no
     * setting to announce server switches: that would let players track each other.
     */
    public record JoinLeave(boolean enabled, String silentPermission) {

        public static final JoinLeave DEFAULTS = new JoinLeave(true, "bspva.joinleave.silent");

        public boolean hasSilentPermission() {
            return !silentPermission.isBlank();
        }
    }

    /**
     * Settings for the network tab list (feature 3, decisions D3, D9, D16). {@code rankRefreshSeconds}: how often each
     * online player's LuckPerms user is reloaded from storage, so a rank changed on a backend shows without a relog
     * (bug B6); 0 switches it off.
     */
    public record TabList(boolean enabled, int refreshSeconds, String staffPermission, int rankRefreshSeconds) {

        public static final TabList DEFAULTS = new TabList(true, 3, "bspva.tab.staff", 30);

        public boolean hasStaffPermission() {
            return !staffPermission.isBlank();
        }
    }

    /** Settings for {@code /players} (feature 3, decisions D8, D16). */
    public record Players(boolean enabled, String serversPermission) {

        public static final Players DEFAULTS = new Players(true, "bspva.players.servers");

        public boolean hasServersPermission() {
            return !serversPermission.isBlank();
        }
    }

    /** Settings for shared chat (feature 2, decisions D5, D6). */
    public record Chat(boolean enabled, boolean useBackendFormatting, boolean logToConsole) {

        public static final Chat DEFAULTS = new Chat(true, true, true);
    }

    /**
     * Settings for the BSP Discord bot (BSP-Core request VA-D1, decisions D20 to D23). The bot's token and the Redis
     * password are deliberately not settings: they come only from the environment variables {@code BSP_DISCORD_TOKEN}
     * and {@code BSP_REDIS_PASSWORD}, so they are never in a file. Discord ids are 0 when unset.
     */
    public record Discord(boolean enabled, long guildId, long alertChannelId, String redisHost, int redisPort,
                          String redisUser, String redisChannel, int wrongCodesPerTenMinutes) {

        public static final Discord DEFAULTS = new Discord(false, 0L, 0L, "127.0.0.1", 6379, "", "bsp_core:discord", 5);

        public boolean hasAlertChannel() {
            return alertChannelId != 0L;
        }
    }

    /**
     * Settings for JourneyMap world ids (T19, decisions D28 to D30): the proxy answers {@code worldinfo:world_id} for
     * every backend so each server gets its own map folder on the client. {@code worldIds} maps a server name (lower
     * case) to an id that replaces the derived one; it is checked when the feature starts.
     */
    public record JourneyMap(boolean enabled, boolean debug, boolean debugAllChannels, int switchResendDelayMs,
                             Map<String, String> worldIds) {

        public static final JourneyMap DEFAULTS = new JourneyMap(true, false, false, 1500, Map.of());
    }

    /** Network kicks asked by a backend (BSP-Server Utilities request SU-VA2, decision D36). */
    public record NetworkKick(boolean enabled) {

        public static final NetworkKick DEFAULTS = new NetworkKick(true);
    }

    /**
     * The recent network chat sent to a player joining the network (T25, decision D37): at most {@code lines} lines
     * (1 to 500), none older than {@code maxAgeMinutes} (1 to 1440). Needs shared chat on.
     */
    public record ChatHistory(boolean enabled, int lines, int maxAgeMinutes) {

        public static final ChatHistory DEFAULTS = new ChatHistory(true, 50, 30);
    }

    /**
     * BSP-Core's player reset (decision PR21 in the vault note "Player Reset"): the proxy listens on BSP-Core's Redis
     * channel (the backends' {@code storage.redis channel}) and forgets a reset player's last server. The Redis
     * address and user fall back to the {@code [discord]} ones when left empty here; the password is never a setting
     * (environment variables, see {@code PlayerResetFeature}).
     */
    public record PlayerReset(boolean enabled, String redisHost, int redisPort, String redisUser, String redisChannel) {

        public static final String DEFAULT_CHANNEL = "bsp_core";
        public static final PlayerReset DEFAULTS = new PlayerReset(true, Discord.DEFAULTS.redisHost(),
                Discord.DEFAULTS.redisPort(), Discord.DEFAULTS.redisUser(), DEFAULT_CHANNEL);
    }

    /**
     * BSP-Core's season reset (decision D45): on a {@code season_reset} notice on BSP-Core's Redis channel the proxy
     * forgets every player's last server and disconnects every player. Heard on the {@code [playerReset]}
     * subscription, so it needs {@code playerReset.enabled}.
     */
    public record SeasonReset(boolean enabled) {

        public static final SeasonReset DEFAULTS = new SeasonReset(true);
    }

    /**
     * The website's public player count (website request 21, decision D47): {@code GET <path>} on the plugin's web server
     * (the one behind the Fourthwall webhook, {@code [http]} in store.toml) answers {@code {"online":N,"max":M}}. Off by
     * default. {@code allowedOrigins}: the sites whose pages may read it; "*" allows any.
     */
    public record Status(boolean enabled, String path, List<String> allowedOrigins) {

        public static final Status DEFAULTS = new Status(false, "/status",
                List.of("https://buildsecureprotect.com", "https://www.buildsecureprotect.com"));
    }

    public static PluginConfig defaults() {
        return new PluginConfig(LastServer.DEFAULTS, JoinLeave.DEFAULTS, TabList.DEFAULTS, Players.DEFAULTS, Chat.DEFAULTS,
                Discord.DEFAULTS, JourneyMap.DEFAULTS, NetworkKick.DEFAULTS, ChatHistory.DEFAULTS, PlayerReset.DEFAULTS,
                SeasonReset.DEFAULTS, Status.DEFAULTS);
    }

    /** Creates the file from the template when it is missing, then reads it. A broken file falls back to the defaults. */
    public static PluginConfig load(Path dataDirectory, Logger logger) {
        Path file = dataDirectory.resolve(FILE_NAME);
        try {
            Files.createDirectories(dataDirectory);
            if (Files.notExists(file)) {
                try (InputStream in = PluginConfig.class.getResourceAsStream("/" + FILE_NAME)) {
                    if (in == null) {
                        throw new IOException("bundled " + FILE_NAME + " is missing from the jar");
                    }
                    Files.copy(in, file);
                }
                logger.info("Wrote the default {}", file);
            }
            return parse(new Toml().read(file.toFile()));
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read {}; using the defaults ({})", file, e.toString());
            return defaults();
        }
    }

    static PluginConfig parse(Toml toml) {
        Discord discord = parseDiscord(toml.getTable("discord"));
        return new PluginConfig(parseLastServer(toml.getTable("lastServer")), parseJoinLeave(toml.getTable("joinLeave")),
                parseTabList(toml.getTable("tabList")), parsePlayers(toml.getTable("players")), parseChat(toml.getTable("chat")),
                discord, parseJourneyMap(toml.getTable("journeyMap")),
                parseNetworkKick(toml.getTable("networkKick")), parseChatHistory(toml.getTable("chatHistory")),
                parsePlayerReset(toml.getTable("playerReset"), discord), parseSeasonReset(toml.getTable("seasonReset")),
                parseStatus(toml.getTable("status")));
    }

    private static SeasonReset parseSeasonReset(Toml section) {
        if (section == null) {
            return SeasonReset.DEFAULTS;
        }
        return new SeasonReset(section.getBoolean("enabled", SeasonReset.DEFAULTS.enabled()));
    }

    /** Empty {@code redisHost} / {@code redisUser} and a {@code redisPort} of 0 (or missing keys) take the {@code [discord]} values. */
    private static PlayerReset parsePlayerReset(Toml section, Discord discord) {
        if (section == null) {
            return new PlayerReset(PlayerReset.DEFAULTS.enabled(), discord.redisHost(), discord.redisPort(),
                    discord.redisUser(), PlayerReset.DEFAULT_CHANNEL);
        }
        String host = section.getString("redisHost", "").trim();
        long port = section.getLong("redisPort", 0L);
        String user = section.getString("redisUser", "").trim();
        String channel = section.getString("redisChannel", PlayerReset.DEFAULT_CHANNEL).trim();
        return new PlayerReset(
                section.getBoolean("enabled", PlayerReset.DEFAULTS.enabled()),
                host.isEmpty() ? discord.redisHost() : host,
                port <= 0L ? discord.redisPort() : (int) Math.min(65535L, port),
                user.isEmpty() ? discord.redisUser() : user,
                channel.isEmpty() ? PlayerReset.DEFAULT_CHANNEL : channel);
    }

    private static ChatHistory parseChatHistory(Toml section) {
        ChatHistory d = ChatHistory.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new ChatHistory(
                section.getBoolean("enabled", d.enabled()),
                (int) Math.min(500L, Math.max(1L, section.getLong("lines", (long) d.lines()))),
                (int) Math.min(1440L, Math.max(1L, section.getLong("maxAgeMinutes", (long) d.maxAgeMinutes()))));
    }

    private static Status parseStatus(Toml section) {
        Status d = Status.DEFAULTS;
        if (section == null) {
            return d;
        }
        String path = section.getString("path", d.path()).trim();
        if (path.isEmpty()) {
            path = d.path();
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        List<String> origins = d.allowedOrigins();
        if (section.contains("allowedOrigins")) {
            origins = section.getList("allowedOrigins", List.<Object>of()).stream().map(String::valueOf).map(String::trim)
                    .filter(o -> !o.isEmpty()).toList();
        }
        return new Status(section.getBoolean("enabled", d.enabled()), path, List.copyOf(origins));
    }

    private static NetworkKick parseNetworkKick(Toml section) {
        NetworkKick d = NetworkKick.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new NetworkKick(section.getBoolean("enabled", d.enabled()));
    }

    private static JourneyMap parseJourneyMap(Toml section) {
        JourneyMap d = JourneyMap.DEFAULTS;
        if (section == null) {
            return d;
        }
        Map<String, String> ids = new TreeMap<>();
        Toml table = section.getTable("worldIds");
        if (table != null) {
            for (Map.Entry<String, Object> e : table.toMap().entrySet()) {
                String server = unquote(e.getKey()).trim().toLowerCase(Locale.ROOT);
                if (!server.isEmpty() && e.getValue() != null) {
                    ids.put(server, e.getValue().toString().trim());
                }
            }
        }
        return new JourneyMap(
                section.getBoolean("enabled", d.enabled()),
                section.getBoolean("debug", d.debug()),
                section.getBoolean("debugAllChannels", d.debugAllChannels()),
                (int) Math.max(0L, Math.min(60_000L, section.getLong("switchResendDelayMs", (long) d.switchResendDelayMs()))),
                Map.copyOf(ids));
    }

    private static String unquote(String key) {
        return key.length() >= 2 && key.startsWith("\"") && key.endsWith("\"") ? key.substring(1, key.length() - 1) : key;
    }

    private static Discord parseDiscord(Toml section) {
        Discord d = Discord.DEFAULTS;
        if (section == null) {
            return d;
        }
        String channel = section.getString("redisChannel", d.redisChannel()).trim();
        return new Discord(
                section.getBoolean("enabled", d.enabled()),
                snowflake(section, "guildId"),
                snowflake(section, "alertChannelId"),
                section.getString("redisHost", d.redisHost()).trim(),
                (int) Math.max(1L, Math.min(65535L, section.getLong("redisPort", (long) d.redisPort()))),
                section.getString("redisUser", d.redisUser()).trim(),
                channel.isEmpty() ? d.redisChannel() : channel,
                (int) Math.max(0L, section.getLong("wrongCodesPerTenMinutes", (long) d.wrongCodesPerTenMinutes())));
    }

    /** A Discord id written as a quoted string (recommended) or a bare number; 0 when missing or not a number. */
    static long snowflake(Toml section, String key) {
        Object value = section.toMap().get(key);
        String text = value == null ? "" : value.toString().trim();
        if (text.isEmpty()) {
            return 0L;
        }
        try {
            long id = Long.parseLong(text);
            return id > 0 ? id : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static Chat parseChat(Toml section) {
        Chat d = Chat.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new Chat(
                section.getBoolean("enabled", d.enabled()),
                section.getBoolean("useBackendFormatting", d.useBackendFormatting()),
                section.getBoolean("logToConsole", d.logToConsole()));
    }

    private static TabList parseTabList(Toml section) {
        TabList d = TabList.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new TabList(
                section.getBoolean("enabled", d.enabled()),
                (int) Math.max(1L, section.getLong("refreshSeconds", (long) d.refreshSeconds())),
                section.getString("staffPermission", d.staffPermission()).trim(),
                (int) Math.max(0L, section.getLong("rankRefreshSeconds", (long) d.rankRefreshSeconds())));
    }

    private static Players parsePlayers(Toml section) {
        Players d = Players.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new Players(
                section.getBoolean("enabled", d.enabled()),
                section.getString("serversPermission", d.serversPermission()).trim());
    }

    private static JoinLeave parseJoinLeave(Toml section) {
        JoinLeave d = JoinLeave.DEFAULTS;
        if (section == null) {
            return d;
        }
        return new JoinLeave(
                section.getBoolean("enabled", d.enabled()),
                section.getString("silentPermission", d.silentPermission()).trim());
    }

    private static LastServer parseLastServer(Toml section) {
        if (section == null) {
            return LastServer.DEFAULTS;
        }
        LastServer d = LastServer.DEFAULTS;
        List<String> ignored = section.getList("ignoredServers", List.of());
        Set<String> ignoredLower = ignored.stream().map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        int pingSeconds = (int) Math.max(1L, section.getLong("pingSeconds", (long) d.pingSeconds()));
        return new LastServer(
                section.getBoolean("enabled", d.enabled()),
                ignoredLower,
                section.getString("fallbackServer", d.fallbackServer()).trim(),
                pingSeconds,
                section.getBoolean("importVelocityRememberServer", d.importVelocityRememberServer()));
    }
}
