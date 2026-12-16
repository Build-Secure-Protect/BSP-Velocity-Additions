package com.mrgregles.bsp_velocity_additions.store;

import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.web.StatusEndpoint;
import com.mrgregles.bsp_velocity_additions.web.WebServer;
import com.velocitypowered.api.proxy.ProxyServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.mrgregles.bsp_velocity_additions.store.StoreTesting.order;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** D47: the Fourthwall webhook and the status endpoint share one server, and the webhook behaves exactly as before. */
class SharedWebServerTest {

    private static final String SECRET = "shared-secret";
    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private final HttpClient client = HttpClient.newHttpClient();
    private WebServer web;
    private StoreFeature feature;

    @AfterEach
    void stop() {
        if (feature != null) {
            feature.stop();
        }
        if (web != null) {
            web.close();
        }
        threads.shutdownNow();
    }

    private HttpResponse<String> send(String method, String path, String body, String signature) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.port() + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) {
            b.header(WebhookReceiver.SIGNATURE_HEADER, signature);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String sign(String body) {
        return WebhookReceiver.sign(body.getBytes(StandardCharsets.UTF_8), SECRET.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void bothAnswerOnOnePortAndTheWebhookKeepsItsAnswers() throws Exception {
        web = WebServer.start("127.0.0.1", 0, threads, mock(Logger.class));
        web.route("/status", new StatusEndpoint(() -> 4, () -> 100, List.of("*"), mock(Logger.class))::handle);
        List<String> stored = new ArrayList<>();
        WebhookReceiver receiver = WebhookReceiver.attach(web, StoreConfig.Http.DEFAULTS, SECRET,
                (env, body) -> stored.add(env.id()), id -> { }, mock(Logger.class));
        String event = StoreTesting.envelope("weve_s", Fourthwall.ORDER_PLACED, true, new com.google.gson.JsonObject());

        assertEquals(200, send("POST", "/fourthwall/webhook", event, sign(event)).statusCode());
        assertEquals(List.of("weve_s"), stored);
        assertEquals(401, send("POST", "/fourthwall/webhook", event, null).statusCode());
        assertEquals(401, send("POST", "/fourthwall/webhook", event, sign(event + " ")).statusCode());
        assertEquals(405, send("GET", "/fourthwall/webhook", null, null).statusCode());
        assertEquals("{\"online\":4,\"max\":100}", send("GET", "/status", null, null).body());
        assertEquals(405, send("POST", "/status", event, sign(event)).statusCode(), "the webhook never answers on /status");
        assertEquals(404, send("POST", "/other", event, sign(event)).statusCode());

        receiver.close();
        assertEquals(404, send("POST", "/fourthwall/webhook", event, sign(event)).statusCode(), "closing it removes only its path");
        assertEquals(200, send("GET", "/status", null, null).statusCode());
    }

    @Test
    void theStoreServesItsWebhookOnTheSharedServerAndLeavesItRunningWhenItStops(@TempDir Path dir) throws Exception {
        web = WebServer.start("127.0.0.1", 0, threads, mock(Logger.class));
        web.route("/status", new StatusEndpoint(() -> 0, () -> 100, List.of("*"), mock(Logger.class))::handle);
        StoreAuditTest.Flaky ds = new StoreAuditTest.Flaky();
        ProxyServer proxy = mock(ProxyServer.class);
        when(proxy.getAllPlayers()).thenReturn(List.of());
        when(proxy.getAllServers()).thenReturn(List.of());
        when(proxy.getPlayer(any(String.class))).thenReturn(Optional.empty());
        StoreConfig d = StoreConfig.defaults();
        StoreConfig config = new StoreConfig(true, new StoreConfig.Http("127.0.0.1", 1, "/fourthwall/webhook", 1_048_576),
                new StoreConfig.Fourthwall("http://127.0.0.1:9", "https://shop.example.com", true, true), d.database(),
                new StoreConfig.Mojang("http://127.0.0.1:9/", 60), d.membership(), d.reconcile(), d.security());
        Secrets secrets = Secrets.read(Map.of(Secrets.WEBHOOK_SECRET, SECRET, Secrets.API_USERNAME, "u", Secrets.API_PASSWORD, "p",
                Secrets.DB_PASSWORD, "d")::get);
        feature = new StoreFeature(proxy, dir, Messages.defaults(), mock(Logger.class), config, StoreTesting.rewards(), secrets,
                ShopDatabase.direct(ds, mock(Logger.class)));
        feature.useWebServer(web);
        feature.connectTick();

        assertEquals(web.port(), feature.receiverPort(), "no second server: the store's own port 1 was never opened");
        String event = StoreTesting.envelope("weve_c", Fourthwall.ORDER_PLACED, false,
                order("ord_c", "CCC1", "a@b.c", "Steve", "CONFIRMED", "BSP-RANK-VIP", 1));
        assertEquals(200, send("POST", "/fourthwall/webhook", event, sign(event)).statusCode());
        try (Connection c = ds.getConnection()) {
            assertEquals(1L, ((Number) StoreTesting.query(c, "SELECT COUNT(*) AS n FROM shop_events").get(0).get("n")).longValue());
        }

        feature.stop();
        feature = null;
        assertFalse(web.routes("/fourthwall/webhook"));
        assertTrue(web.routes("/status"));
        assertEquals(200, send("GET", "/status", null, null).statusCode());
    }
}
