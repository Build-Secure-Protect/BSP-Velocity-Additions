package com.mrgregles.bsp_velocity_additions.web;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.velocitypowered.api.proxy.Player;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * The website's public player count (its request 21, decision D47): {@code GET <path>} answers
 * {@code {"online":N,"max":M}} and nothing else: no names, servers or versions. {@code online} counts players on a
 * server, leaving out staff with the join-and-leave silent permission (the plugin's own "silent" staff). {@code max} is
 * the proxy's {@code show-max-players}. Browsers on the website's origins may read it (CORS, preflight answered); any
 * other method is 405. Cached by browsers for 30 s.
 */
public final class StatusEndpoint {

    /** The answer is worked out at most this often, however often the public endpoint is asked. */
    static final long CACHE_NANOS = 5_000_000_000L;

    private record Answer(String json, long at) {
    }

    private final IntSupplier online;
    private final IntSupplier max;
    private final Set<String> origins;
    private final Logger logger;
    private final LongSupplier nanoClock;
    private volatile Answer cached;

    public StatusEndpoint(IntSupplier online, IntSupplier max, List<String> allowedOrigins, Logger logger) {
        this(online, max, allowedOrigins, logger, System::nanoTime);
    }

    StatusEndpoint(IntSupplier online, IntSupplier max, List<String> allowedOrigins, Logger logger, LongSupplier nanoClock) {
        this.online = online;
        this.max = max;
        this.origins = allowedOrigins.stream().map(StatusEndpoint::origin).collect(Collectors.toUnmodifiableSet());
        this.logger = logger;
        this.nanoClock = nanoClock;
    }

    /** The JSON, reused for {@link #CACHE_NANOS}: anyone may ask, so the work per request stays bounded. */
    private String json() {
        long now = nanoClock.getAsLong();
        Answer a = cached;
        if (a == null || now - a.at() >= CACHE_NANOS) {
            a = new Answer("{\"online\":" + Math.max(0, online.getAsInt()) + ",\"max\":" + Math.max(0, max.getAsInt()) + "}", now);
            cached = a;
        }
        return a.json();
    }

    /** Players on a server, without silent staff ({@code silentPermission} blank: nobody is left out). */
    public static int count(Collection<Player> players, String silentPermission) {
        int n = 0;
        for (Player p : players) {
            if (p.getCurrentServer().isEmpty()) {
                continue;
            }
            if (!silentPermission.isBlank() && p.hasPermission(silentPermission)) {
                continue;
            }
            n++;
        }
        return n;
    }

    /** "https://Example.com/" and "https://example.com" are the same origin. */
    static String origin(String s) {
        String o = s.trim();
        while (o.endsWith("/")) {
            o = o.substring(0, o.length() - 1);
        }
        return o.toLowerCase(Locale.ROOT);
    }

    public void handle(HttpExchange ex) throws IOException {
        try (ex) {
            Headers h = ex.getResponseHeaders();
            String from = ex.getRequestHeaders().getFirst("Origin");
            if (origins.contains("*")) {
                h.set("Access-Control-Allow-Origin", "*");
            } else if (from != null && origins.contains(origin(from))) {
                h.set("Access-Control-Allow-Origin", from.trim());
                h.add("Vary", "Origin");
            } else {
                h.add("Vary", "Origin");
            }
            switch (ex.getRequestMethod()) {
                case "GET" -> {
                    h.set("Cache-Control", "public, max-age=30");
                    WebServer.reply(ex, 200, "application/json", json());
                }
                case "OPTIONS" -> {
                    h.set("Allow", "GET, OPTIONS");
                    h.set("Access-Control-Allow-Methods", "GET, OPTIONS");
                    h.set("Access-Control-Max-Age", "86400");
                    ex.sendResponseHeaders(204, -1);
                }
                default -> {
                    h.set("Allow", "GET, OPTIONS");
                    WebServer.reply(ex, 405, "text/plain; charset=utf-8", "method not allowed");
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Status: request failed: {}", e.toString());
        }
    }
}
