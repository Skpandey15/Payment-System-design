package com.paygate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls the running gateway the way a shop's server would. */
final class Api {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Reply(int status, String contentType, JsonNode body) {
        String text(String field) {
            return body.path(field).asString();
        }
    }

    record TestShop(long id, String key) {
    }

    private final int port;

    Api(int port) {
        this.port = port;
    }

    /** Writes the row by hand, so the stored form of a key is fixed by a test. */
    static TestShop newShop(JdbcClient jdbc) {
        String key = "sk_test_" + UUID.randomUUID().toString().replace("-", "");
        long id = jdbc.sql("INSERT INTO api.merchant (name, secret_key_hash) VALUES (?, ?) RETURNING id")
                .params("test shop", sha256(key))
                .query(Long.class).single();
        return new TestShop(id, key);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    Reply post(String path, String key, String body) {
        return send(request(path, key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    Reply get(String path, String key) {
        return send(request(path, key).GET());
    }

    HttpRequest.Builder request(String path, String key) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        return key == null ? builder : builder.header("Authorization", "Bearer " + key);
    }

    /** Every reply that passes through here is also checked against api/openapi.yaml. */
    Reply send(HttpRequest.Builder request) {
        try {
            var sent = request.build();
            var response = CLIENT.send(sent, HttpResponse.BodyHandlers.ofString());
            var reply = new Reply(response.statusCode(),
                    response.headers().firstValue("Content-Type").orElse(""),
                    response.body().isEmpty() ? JSON.createObjectNode() : JSON.readTree(response.body()));
            Contract.check(sent.method(), sent.uri().getRawPath(), reply.status(), reply.contentType(), reply.body());
            return reply;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
