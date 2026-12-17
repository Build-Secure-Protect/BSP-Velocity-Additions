package com.mrgregles.bsp_velocity_additions.access;

import com.moandjiezana.toml.Toml;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code access.toml}: maintenance mode and the network whitelist (task T32, decision D48). Everything here except
 * {@code enabled} and {@code [redis]} is re-read by {@code /maintenance reload}. What is switched on (maintenance, the
 * whitelist, the allow list) is not here but in {@code access-state.json}, written by the plugin.
 */
public record AccessSettings(boolean enabled, String bypassPermission, String adminPermission,
                             List<String> startingAllowList, int warnSeconds, boolean serverList,
                             Lockout lockout, Redis redis) {

    public static final String FILE_NAME = "access.toml";

    /** Refused joins: {@code maxFailures} within {@code windowSeconds} block that IP or name for {@code lockoutSeconds}. */
    public record Lockout(boolean enabled, int maxFailures, int windowSeconds, int lockoutSeconds, boolean byIp,
                          boolean byName) {
        public static final Lockout DEFAULTS = new Lockout(true, 5, 300, 600, true, true);
    }

    /** The Staff Panel's link: commands in on {@code commandChannel}, the state out on {@code stateChannel} and {@code stateKey}. */
    public record Redis(boolean enabled, String host, int port, String user, String commandChannel,
                        String stateChannel, String stateKey) {
        public static final String COMMAND_CHANNEL = "bsp_velocity_additions:access";
        public static final String STATE_CHANNEL = "bsp_velocity_additions:access_state";
        public static final String STATE_KEY = "bsp_velocity_additions:access_state";
    }

    public static AccessSettings defaults(PluginConfig.Discord discord) {
        return new AccessSettings(false, "bspva.access.bypass", "bspva.access.admin", List.of("bspadmin", "mrgregles"),
                60, true, Lockout.DEFAULTS,
                new Redis(true, discord.redisHost(), discord.redisPort(), discord.redisUser(), Redis.COMMAND_CHANNEL,
                        Redis.STATE_CHANNEL, Redis.STATE_KEY));
    }

    /**
     * Reads {@code access.toml}, writing the bundled one first when it is missing.
     *
     * @throws IllegalArgumentException when the file cannot be read or a value is out of range; the message says what
     */
    public static AccessSettings load(Path dataDirectory, PluginConfig.Discord discord, Logger logger) {
        Path file = dataDirectory.resolve(FILE_NAME);
        try {
            Files.createDirectories(dataDirectory);
            if (Files.notExists(file)) {
                try (InputStream in = AccessSettings.class.getResourceAsStream("/" + FILE_NAME)) {
                    if (in == null) {
                        throw new IOException("bundled " + FILE_NAME + " is missing from the jar");
                    }
                    Files.copy(in, file);
                }
                logger.info("Wrote the default {}", file);
            }
            return parse(new Toml().read(file.toFile()), discord);
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException(FILE_NAME + " could not be read: " + firstLine(e.getMessage()), e);
        }
    }

    static AccessSettings parse(Toml toml, PluginConfig.Discord discord) {
        AccessSettings d = defaults(discord);
        List<String> names = new ArrayList<>();
        List<Object> raw = toml.getList("startingAllowList", List.of());
        for (Object o : raw) {
            String name = String.valueOf(o).trim();
            if (!AccessState.isValidName(name)) {
                throw new IllegalArgumentException("startingAllowList: \"" + name + "\" is not a Minecraft name");
            }
            names.add(name);
        }
        int warn = range("warnSeconds", toml.getLong("warnSeconds", (long) d.warnSeconds()), 0, 600);
        Toml l = toml.getTable("lockout");
        Lockout lockout = l == null ? Lockout.DEFAULTS : new Lockout(
                l.getBoolean("enabled", Lockout.DEFAULTS.enabled()),
                range("lockout.maxFailures", l.getLong("maxFailures", (long) Lockout.DEFAULTS.maxFailures()), 1, 1000),
                range("lockout.windowSeconds", l.getLong("windowSeconds", (long) Lockout.DEFAULTS.windowSeconds()), 1, 86_400),
                range("lockout.lockoutSeconds", l.getLong("lockoutSeconds", (long) Lockout.DEFAULTS.lockoutSeconds()), 1, 86_400),
                l.getBoolean("byIp", Lockout.DEFAULTS.byIp()),
                l.getBoolean("byName", Lockout.DEFAULTS.byName()));
        Toml r = toml.getTable("redis");
        Redis redis = d.redis();
        if (r != null) {
            String host = r.getString("redisHost", "").trim();
            long port = r.getLong("redisPort", 0L);
            String user = r.getString("redisUser", "").trim();
            redis = new Redis(r.getBoolean("enabled", true),
                    host.isEmpty() ? discord.redisHost() : host,
                    port <= 0L ? discord.redisPort() : range("redis.redisPort", port, 1, 65535),
                    user.isEmpty() ? discord.redisUser() : user,
                    nonBlank(r, "commandChannel", Redis.COMMAND_CHANNEL),
                    nonBlank(r, "stateChannel", Redis.STATE_CHANNEL),
                    nonBlank(r, "stateKey", Redis.STATE_KEY));
        }
        return new AccessSettings(toml.getBoolean("enabled", d.enabled()),
                nonBlank(toml, "bypassPermission", d.bypassPermission()),
                nonBlank(toml, "adminPermission", d.adminPermission()),
                List.copyOf(names), warn, toml.getBoolean("serverList", d.serverList()), lockout, redis);
    }

    private static String nonBlank(Toml t, String key, String fallback) {
        String v = t.getString(key, fallback).trim();
        return v.isEmpty() ? fallback : v;
    }

    private static int range(String key, long value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " must be between " + min + " and " + max + " (it is " + value + ")");
        }
        return (int) value;
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "unknown error";
        }
        int nl = s.indexOf('\n');
        String line = nl < 0 ? s : s.substring(0, nl);
        return line.length() > 300 ? line.substring(0, 300) + "..." : line;
    }
}
