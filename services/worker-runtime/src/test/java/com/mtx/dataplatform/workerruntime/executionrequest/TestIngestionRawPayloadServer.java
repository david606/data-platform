package com.mtx.dataplatform.workerruntime.executionrequest;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Test-only Ingestion endpoint serving immutable payloads with their SHA-256 digest. */
final class TestIngestionRawPayloadServer {
    private static final String PREFIX = "/internal/ingestion/records/";
    private static final ConcurrentMap<String, byte[]> PAYLOADS = new ConcurrentHashMap<>();
    private static HttpServer server;

    private TestIngestionRawPayloadServer() {}

    static synchronized String start() {
        if (server == null) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext(PREFIX, exchange -> {
                    String path = exchange.getRequestURI().getPath();
                    String suffix = "/raw-payload";
                    if (!"GET".equals(exchange.getRequestMethod()) || !path.endsWith(suffix)) {
                        exchange.sendResponseHeaders(404, -1);
                        exchange.close();
                        return;
                    }
                    String id = path.substring(PREFIX.length(), path.length() - suffix.length());
                    byte[] payload = PAYLOADS.get(id);
                    if (payload == null) {
                        exchange.sendResponseHeaders(404, -1);
                        exchange.close();
                        return;
                    }
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.getResponseHeaders().set("X-Payload-SHA256", sha256(payload));
                    exchange.sendResponseHeaders(200, payload.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(payload);
                    }
                });
                server.start();
            } catch (IOException exception) {
                throw new IllegalStateException("TEST_INGESTION_SERVER_START_FAILED", exception);
            }
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    static InputReference register(String json) {
        start();
        String id = UUID.randomUUID().toString();
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        PAYLOADS.put(id, payload);
        return new InputReference("ingestion-record/" + id + "/raw-payload", sha256(payload));
    }

    static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
            PAYLOADS.clear();
        }
    }

    private static String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA_256_UNAVAILABLE", exception);
        }
    }

    record InputReference(String ref, String digest) {}
}
