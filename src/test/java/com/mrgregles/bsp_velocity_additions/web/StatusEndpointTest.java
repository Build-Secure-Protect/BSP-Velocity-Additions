package com.mrgregles.bsp_velocity_additions.web;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Website request 21, decision D47: the public player count, on a real local port, called with a real HTTP client. */
class StatusEndpointTest {

    static final List<String> SITE = List.of("https://buildsecureprotect.com", "https://www.buildsecureprotect.com");

    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private final HttpClient client = HttpClient.newHttpClient();
    private WebServer web;

    private int serve(int online, int max, List<String> origins) throws Exception {
        web = WebServer.start("127.0.0.1", 0, threads, mock(Logger.class));
        web.route("/status", new StatusEndpoint(() -> online, () -> max, origins, mock(Logger.class))::handle);
        return web.port();
    }

    @AfterEach
    void stop() {
        if (web != null) {
            web.close();
        }
        threads.shutdownNow();
    }

    private HttpResponse<String> send(int port, String method, String path, String origin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (origin != null) {
            b.header("Origin", origin);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void getAnswersOnlineAndMaxAsJsonWithTheAskedHeaders() throws Exception {
        int port = serve(12, 200, SITE);

        HttpResponse<String> r = send(port, "GET", "/status", "https://buildsecureprotect.com");

        assertEquals(200, r.statusCode());
        assertEquals("{\"online\":12,\"max\":200}", r.body());
        assertEquals("application/json", r.headers().firstValue("Content-Type").orElse(""));
        assertEquals("public, max-age=30", r.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("https://buildsecureprotect.com", r.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals("https://www.buildsecureprotect.com", send(port, "GET", "/status", "https://www.buildsecureprotect.com")
                .headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    }

    @Test
    void anotherSiteGetsNoCorsPermissionAndNoOriginStillGetsTheCount() throws Exception {
        int port = serve(3, 50, SITE);

        HttpResponse<String> other = send(port, "GET", "/status", "https://evil.example");
        assertEquals(200, other.statusCode());
        assertTrue(other.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
        assertEquals("{\"online\":3,\"max\":50}", send(port, "GET", "/status", null).body());
    }

    @Test
    void originsAreComparedWithoutCaseOrATrailingSlashAndStarAllowsAny() throws Exception {
        int port = serve(1, 2, List.of("https://BuildSecureProtect.com/"));
        assertEquals("https://buildsecureprotect.com", send(port, "GET", "/status", "https://buildsecureprotect.com")
                .headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        web.close();
        port = serve(1, 2, List.of("*"));
        assertEquals("*", send(port, "GET", "/status", "https://anything.example")
                .headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    }

    @Test
    void optionsAnswersThePreflightAndEveryOtherMethodIs405() throws Exception {
        int port = serve(5, 100, SITE);

        HttpResponse<String> pre = send(port, "OPTIONS", "/status", "https://buildsecureprotect.com");
        assertEquals(204, pre.statusCode());
        assertEquals("GET, OPTIONS", pre.headers().firstValue("Access-Control-Allow-Methods").orElse(""));
        assertEquals("https://buildsecureprotect.com", pre.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        for (String m : List.of("POST", "PUT", "DELETE", "HEAD", "PATCH")) {
            HttpResponse<String> r = send(port, m, "/status", null);
            assertEquals(405, r.statusCode(), m);
            assertEquals("GET, OPTIONS", r.headers().firstValue("Allow").orElse(""), m);
        }
        assertEquals(404, send(port, "GET", "/status/x", null).statusCode());
        assertEquals(404, send(port, "GET", "/", null).statusCode());
    }

    @Test
    void theCountIsWorkedOutAtMostOnceEveryFiveSeconds() throws Exception {
        int[] asked = {0};
        long[] now = {1_000_000_000L};
        web = WebServer.start("127.0.0.1", 0, threads, mock(Logger.class));
        web.route("/status", new StatusEndpoint(() -> ++asked[0], () -> 100, SITE, mock(Logger.class), () -> now[0])::handle);
        int port = web.port();

        assertEquals("{\"online\":1,\"max\":100}", send(port, "GET", "/status", null).body());
        assertEquals("{\"online\":1,\"max\":100}", send(port, "GET", "/status", null).body());
        now[0] += 4_900_000_000L;
        send(port, "GET", "/status", null);
        assertEquals(1, asked[0], "within 5 s the first answer is reused");
        now[0] += 200_000_000L;
        assertEquals("{\"online\":2,\"max\":100}", send(port, "GET", "/status", null).body());
    }

    private static Player player(boolean onServer, boolean silent) {
        Player p = mock(Player.class);
        when(p.getCurrentServer()).thenReturn(onServer ? Optional.of(mock(ServerConnection.class)) : Optional.empty());
        when(p.hasPermission("bspva.joinleave.silent")).thenReturn(silent);
        return p;
    }

    @Test
    void theCountLeavesOutPlayersStillJoiningAndSilentStaff() {
        List<Player> players = List.of(player(true, false), player(true, false), player(false, false), player(true, true));

        assertEquals(2, StatusEndpoint.count(players, "bspva.joinleave.silent"));
        assertEquals(3, StatusEndpoint.count(players, ""), "no silent permission configured: nobody is left out");
    }

    @Test
    void theAnswerNeverNamesAnyone() throws Exception {
        int port = serve(7, 100, SITE);
        String body = send(port, "GET", "/status", null).body();
        assertFalse(body.matches("(?s).*[A-Za-z_]{3,}\"\\s*:\\s*\".*"), "only numbers: " + body);
    }
}
