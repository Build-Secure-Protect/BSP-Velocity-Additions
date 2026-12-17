package com.mrgregles.bsp_velocity_additions.access;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mrgregles.bsp_velocity_additions.discord.RespRedis;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * The Staff Panel's link to maintenance and the whitelist (D48 point 1), over Redis. Contract in {@code docs/API.md},
 * "Redis: maintenance and the whitelist".
 * <ul>
 *   <li>In, on {@code commandChannel}: {@code {"v":1,"id":"…","kind":"…","by":"…"}} with kind {@code maintenance_on}
 *       (optional {@code minutes}), {@code maintenance_off}, {@code whitelist_on}, {@code whitelist_off},
 *       {@code allow_add} / {@code allow_remove} ({@code name}), or {@code state}. Other versions and kinds are ignored.</li>
 *   <li>Out: the state as JSON, written to {@code stateKey} (expiring after 3 minutes, so a stopped proxy's state
 *       disappears) and published on {@code stateChannel}, after every change and once a minute. The answer to a
 *       command carries {@code "result":{"id":…,"ok":…,"message":…}}.</li>
 * </ul>
 * Anyone who can publish on the command channel can switch maintenance; Redis' own login and ACL are the protection.
 */
public final class AccessRedis {

    public static final String PASSWORD_VARIABLE = "BSP_ACCESS_REDIS_PASSWORD";
    public static final String FALLBACK_PASSWORD_VARIABLE = "BSP_REDIS_PASSWORD";
    static final int VERSION = 1;
    static final long STATE_TTL_SECONDS = 180L;
    static final long REPUBLISH_MS = 60_000L;

    /** Where the state goes: Redis in the plugin, a list in tests. */
    interface Sink {
        void setExpiring(String key, String value, long seconds) throws IOException;

        void publish(String channel, String message) throws IOException;
    }

    /** A command as read from the channel. */
    record Command(String id, String kind, String by, long minutes, String name) {
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final AccessFeature feature;
    private final AccessSettings.Redis settings;
    private final Sink sink;
    private final IntSupplier online;
    private final LongSupplier clock;
    private final Logger logger;
    private RespRedis redis;
    private Runnable cancelRepublish;
    private volatile boolean failing;
    /** Set while a command from the panel is carried out, so its change is published once, with the result. */
    private final ThreadLocal<Boolean> handling = ThreadLocal.withInitial(() -> false);

    AccessRedis(AccessFeature feature, AccessSettings.Redis settings, Sink sink, IntSupplier online, LongSupplier clock,
                Logger logger) {
        this.feature = feature;
        this.settings = settings;
        this.sink = sink;
        this.online = online;
        this.clock = clock;
        this.logger = logger;
    }

    /** Connects, listens for commands and starts publishing. Empty when {@code [redis] enabled = false}. */
    static Optional<AccessRedis> start(AccessFeature feature, AccessSettings.Redis settings, AccessFeature.Ticker ticker,
                                       IntSupplier online, LongSupplier clock, Function<String, String> environment,
                                       Logger logger) {
        if (!settings.enabled()) {
            logger.info("Access: [redis] enabled is false; the Staff Panel cannot see or switch maintenance");
            return Optional.empty();
        }
        String password = environment.apply(PASSWORD_VARIABLE);
        if (password == null || password.isBlank()) {
            password = environment.apply(FALLBACK_PASSWORD_VARIABLE);
        }
        if (password == null || password.isBlank()) {
            logger.warn("Access: neither {} nor {} is set; connecting to Redis without a password",
                    PASSWORD_VARIABLE, FALLBACK_PASSWORD_VARIABLE);
            password = "";
        }
        RespRedis resp = new RespRedis(settings.host(), settings.port(), settings.user(), password, logger, "Access",
                "set [redis] redisUser in access.toml and " + PASSWORD_VARIABLE + " to a Redis user that may subscribe to "
                        + settings.commandChannel() + ", publish to " + settings.stateChannel() + " and set "
                        + settings.stateKey());
        Sink sink = new Sink() {
            @Override
            public void setExpiring(String key, String value, long seconds) throws IOException {
                resp.setExpiring(key, value, seconds);
            }

            @Override
            public void publish(String channel, String message) throws IOException {
                resp.publish(channel, message);
            }
        };
        AccessRedis link = new AccessRedis(feature, settings, sink, online, clock, logger);
        link.redis = resp;
        feature.onChange(link::publishChange);
        resp.subscribe(settings.commandChannel(), link::onMessage, () -> link.publish(null));
        link.cancelRepublish = ticker.every(REPUBLISH_MS, () -> link.publish(null));
        logger.info("Access: Staff Panel link on Redis {}:{}, commands on {}, state on {} and key {}",
                settings.host(), settings.port(), settings.commandChannel(), settings.stateChannel(), settings.stateKey());
        return Optional.of(link);
    }

    void stop() {
        if (cancelRepublish != null) {
            cancelRepublish.run();
        }
        if (redis != null) {
            redis.close();
        }
    }

    /** One message from the command channel. @return true when it was a command and was carried out */
    boolean onMessage(String text) {
        Optional<Command> parsed = parse(text);
        if (parsed.isEmpty()) {
            return false;
        }
        Command c = parsed.get();
        handling.set(true);
        AccessFeature.Reply reply;
        try {
            reply = apply(c);
        } finally {
            handling.set(false);
        }
        publish(reply == null ? null : result(c.id(), reply));
        return true;
    }

    /** A change made here, by a command or the time limit: published, unless it is a panel command (published with its result). */
    void publishChange() {
        if (!handling.get()) {
            publish(null);
        }
    }

    private AccessFeature.Reply apply(Command c) {
        String by = c.by().isEmpty() ? "Staff Panel" : c.by() + " (Staff Panel)";
        return switch (c.kind()) {
            case "maintenance_on" -> feature.maintenanceOn(c.minutes() * 60_000L, by);
            case "maintenance_off" -> feature.maintenanceOff(by);
            case "whitelist_on" -> feature.whitelist(true, by);
            case "whitelist_off" -> feature.whitelist(false, by);
            case "allow_add" -> feature.allow(c.name(), by);
            case "allow_remove" -> feature.disallow(c.name(), by);
            case "state" -> null;
            default -> throw new IllegalStateException("unreachable: " + c.kind());
        };
    }

    /** Empty for anything that is not a version-1 command of a known kind (ignored, so the panel may add kinds). */
    static Optional<Command> parse(String text) {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (!root.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject o = root.getAsJsonObject();
            if (!o.has("v") || o.get("v").getAsInt() != VERSION) {
                return Optional.empty();
            }
            String kind = string(o, "kind");
            if (!switch (kind) {
                case "maintenance_on", "maintenance_off", "whitelist_on", "whitelist_off", "allow_add", "allow_remove",
                     "state" -> true;
                default -> false;
            }) {
                return Optional.empty();
            }
            long minutes = o.has("minutes") && !o.get("minutes").isJsonNull() ? o.get("minutes").getAsLong() : 0L;
            if (minutes < 0L || minutes > 7L * 24L * 60L) {
                return Optional.empty();
            }
            return Optional.of(new Command(clip(string(o, "id"), 64), kind, clip(string(o, "by"), 32), minutes,
                    clip(string(o, "name"), 36)));
        } catch (RuntimeException malformed) {
            return Optional.empty();
        }
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() || !e.isJsonPrimitive() ? "" : e.getAsString();
    }

    /** Text from Redis goes into logs and the state: no control characters, a bounded length. */
    private static String clip(String s, int max) {
        String flat = s.replaceAll("\\p{Cntrl}", "").trim();
        return flat.length() > max ? flat.substring(0, max) : flat;
    }

    private static JsonObject result(String id, AccessFeature.Reply reply) {
        JsonObject r = new JsonObject();
        r.addProperty("id", id);
        r.addProperty("ok", reply.ok());
        r.addProperty("message", reply.plain());
        return r;
    }

    /** The state as JSON, with the answer to a command when there is one. */
    String stateJson(JsonObject result) {
        long now = clock.getAsLong();
        AccessState state = feature.state();
        AccessState.Maintenance m = state.maintenance();
        AccessState.Whitelist w = state.whitelist();
        JsonObject o = new JsonObject();
        o.addProperty("v", VERSION);
        o.addProperty("at", now);
        JsonObject mj = new JsonObject();
        boolean on = m.activeAt(now);
        mj.addProperty("on", on);
        mj.addProperty("since", on ? m.since() : 0L);
        mj.addProperty("until", on ? m.until() : 0L);
        mj.addProperty("by", on ? m.by() : "");
        mj.addProperty("warningEndsAt", feature.countdownEndsAt());
        o.add("maintenance", mj);
        JsonObject wj = new JsonObject();
        wj.addProperty("on", w.on());
        wj.addProperty("since", w.since());
        wj.addProperty("by", w.by());
        o.add("whitelist", wj);
        JsonArray allowed = new JsonArray();
        for (AccessState.Allowed a : state.allowed()) {
            JsonObject aj = new JsonObject();
            aj.addProperty("name", a.name());
            aj.addProperty("uuid", a.uuid());
            allowed.add(aj);
        }
        o.add("allowed", allowed);
        o.addProperty("online", online.getAsInt());
        o.addProperty("lockedOut", feature.lockedOutCount());
        if (result != null) {
            o.add("result", result);
        }
        return GSON.toJson(o);
    }

    /** Writes the key and publishes; one warning when Redis stops answering, one line when it is back. */
    void publish(JsonObject result) {
        String json = stateJson(result);
        try {
            sink.setExpiring(settings.stateKey(), json, STATE_TTL_SECONDS);
            sink.publish(settings.stateChannel(), json);
            if (failing) {
                failing = false;
                logger.info("Access: publishing the state to Redis works again");
            }
        } catch (IOException | RuntimeException e) {
            if (!failing) {
                failing = true;
                logger.warn("Access: could not publish the state to Redis ({}); the Staff Panel shows old state until it works",
                        e.getClass().getSimpleName());
            }
        }
    }
}
