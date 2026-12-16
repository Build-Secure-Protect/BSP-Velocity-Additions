package com.mrgregles.bsp_velocity_additions.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * The plugin's one small HTTP server (the JDK's own), shared by the Fourthwall webhook ({@code store/WebhookReceiver})
 * and the public status endpoint ({@link StatusEndpoint}). Each handler owns one exact path; any other path is 404.
 * It listens where {@code store.toml}'s {@code [http]} says (0.0.0.0:8765 in the proxy's container, published on
 * mc-main for cloudflared, decision D38).
 */
public final class WebServer implements AutoCloseable {

    private final HttpServer server;
    private final Map<String, HttpHandler> routes = new ConcurrentHashMap<>();

    private WebServer(HttpServer server) {
        this.server = server;
    }

    public static WebServer start(String bind, int port, ExecutorService executor, Logger logger) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 16);
        WebServer web = new WebServer(server);
        server.createContext("/", web::dispatch);
        server.setExecutor(executor);
        server.start();
        return web;
    }

    public void route(String path, HttpHandler handler) {
        routes.put(path, handler);
    }

    public void unroute(String path) {
        routes.remove(path);
    }

    public boolean routes(String path) {
        return routes.containsKey(path);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void dispatch(HttpExchange ex) throws IOException {
        HttpHandler handler = routes.get(ex.getRequestURI().getPath());
        if (handler != null) {
            handler.handle(ex);
            return;
        }
        try (ex) {
            reply(ex, 404, "text/plain; charset=utf-8", "not found");
        }
    }

    /** A complete answer with a body. */
    public static void reply(HttpExchange ex, int status, String contentType, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(1);
    }
}
