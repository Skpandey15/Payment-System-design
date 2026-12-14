package com.paygate;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;

/** FR-1: a shop creates an order; the same receipt twice gives one order. */
class OrderIT extends IntegrationTest {

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    Api api;
    Api.TestShop shop;

    @BeforeEach
    void aShop() {
        api = new Api(port);
        shop = Api.newShop(jdbc);
    }

    @Test
    void aShopCreatesAnOrderAndReadsItBack() {
        var created = create(shop, 100000, "cart-981");

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.text("id")).matches("ord_[0-9a-f]{32}");
        assertThat(created.text("receipt")).isEqualTo("cart-981");
        assertThat(created.body().path("amountMinor").asLong()).isEqualTo(100000);
        assertThat(created.text("currency")).isEqualTo("INR");
        assertThat(created.text("status")).isEqualTo("CREATED");
        assertThat(Instant.parse(created.text("createdAt"))).isBefore(Instant.now().plusSeconds(60));

        var read = api.get("/v1/orders/" + created.text("id"), shop.key());

        assertThat(read.status()).isEqualTo(200);
        assertThat(read.text("id")).isEqualTo(created.text("id"));
        assertThat(read.body().path("payments").isArray()).isTrue();
        assertThat(read.body().path("payments").size()).isZero();
    }

    @Test
    void theSameReceiptTwiceGivesOneOrder() {
        var first = create(shop, 5000, "twice");
        var second = create(shop, 5000, "twice");

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.text("id")).isEqualTo(first.text("id"));
        assertThat(ordersOf(shop)).isEqualTo(1);
    }

    @Test
    void twentyAtOnceGiveOneOrder() throws Exception {
        var start = new CountDownLatch(1);
        var replies = new ArrayList<Api.Reply>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Api.Reply>> running = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                running.add(pool.submit(() -> {
                    start.await();
                    return create(shop, 7000, "rush");
                }));
            }
            start.countDown();
            for (var each : running) {
                replies.add(each.get());
            }
        }

        assertThat(replies).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(replies).filteredOn(r -> r.status() == 200).hasSize(19);
        assertThat(replies).extracting(r -> r.text("id")).containsOnly(replies.getFirst().text("id"));
        assertThat(ordersOf(shop)).isEqualTo(1);
    }

    @Test
    void theSameReceiptWithAnotherAmountIsRefused() {
        create(shop, 5000, "changed");

        var second = create(shop, 9000, "changed");

        assertProblem(second, 422, "receipt_conflict");
        assertThat(jdbc.sql("SELECT amount_minor FROM payments.payment_order WHERE merchant_id = ?")
                .params(shop.id()).query(Long.class).single()).isEqualTo(5000);
    }

    @Test
    void twoShopsMayUseTheSameReceipt() {
        var mine = create(shop, 5000, "cart-1");
        var theirs = create(Api.newShop(jdbc), 5000, "cart-1");

        assertThat(theirs.status()).isEqualTo(201);
        assertThat(theirs.text("id")).isNotEqualTo(mine.text("id"));
    }

    @Test
    void anotherShopsOrderIsNotFound() {
        var mine = create(shop, 5000, "private");

        var seen = api.get("/v1/orders/" + mine.text("id"), Api.newShop(jdbc).key());

        assertProblem(seen, 404, "not_found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ord_00000000000000000000000000000000", "ord_1", "1", "ord_%27%20OR%201=1"})
    void anOrderThatDoesNotExistIsNotFound(String id) {
        assertProblem(api.get("/v1/orders/" + id, shop.key()), 404, "not_found");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"sk_test_wrong", ""})
    void withoutTheRightKeyNothingHappens(String key) {
        long before = allOrders();

        assertProblem(api.post("/v1/orders", key, order(5000, "no-key")), 401, "unauthorized");
        assertProblem(api.get("/v1/orders/ord_00000000000000000000000000000000", key), 401, "unauthorized");
        assertThat(allOrders()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // amounts: out of range, not whole paise, not a number
            "{'amountMinor':99,'currency':'INR','receipt':'r'}",
            "{'amountMinor':10000001,'currency':'INR','receipt':'r'}",
            "{'amountMinor':100.7,'currency':'INR','receipt':'r'}",
            "{'amountMinor':'5000','currency':'INR','receipt':'r'}",
            "{'amountMinor':99999999999999999999,'currency':'INR','receipt':'r'}",
            // missing, extra or wrong fields
            "{'currency':'INR','receipt':'r'}",
            "{'amountMinor':5000,'receipt':'r'}",
            "{'amountMinor':5000,'currency':'INR'}",
            "{'amountMinor':5000,'currency':'INR','receipt':'r','merchantId':1}",
            "{'amountMinor':5000,'currency':'USD','receipt':'r'}",
            "{'amountMinor':5000,'currency':'INR','receipt':''}",
            "{'amountMinor':5000,'currency':'INR','receipt':'12345678901234567890123456789012345678901'}",
            "{'amountMinor':5000,'currency':'INR','receipt':42}",
            "{'amountMinor':5000,'currency':'INR','receipt':'a\\u0000b'}",
            // not an order at all
            "[]", "null", "{not json", ""})
    void badInputIsRefusedAndNothingIsStored(String body) {
        var reply = api.post("/v1/orders", shop.key(), body.replace('\'', '"'));

        assertProblem(reply, 400, "invalid_request");
        assertThat(ordersOf(shop)).isZero();
    }

    @Test
    void aBodyThatIsNotJsonByTypeIsRefused() {
        var reply = api.send(api.request("/v1/orders", shop.key())
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(order(5000, "plain"))));

        assertProblem(reply, 400, "invalid_request");
    }

    @Test
    void anUnknownPathAnswersInTheSameShape() {
        assertProblem(api.get("/v1/nothing-here", shop.key()), 404, "not_found");
    }

    private Api.Reply create(Api.TestShop owner, long amount, String receipt) {
        return api.post("/v1/orders", owner.key(), order(amount, receipt));
    }

    private static String order(long amount, String receipt) {
        return "{\"amountMinor\":%d,\"currency\":\"INR\",\"receipt\":\"%s\"}".formatted(amount, receipt);
    }

    private static void assertProblem(Api.Reply reply, int status, String code) {
        assertThat(reply.status()).isEqualTo(status);
        assertThat(reply.contentType()).startsWith("application/problem+json");
        assertThat(reply.text("code")).isEqualTo(code);
        assertThat(reply.body().path("status").asInt()).isEqualTo(status);
        assertThat(reply.text("type")).isNotEmpty();
        assertThat(reply.text("title")).isNotEmpty();
    }

    private long ordersOf(Api.TestShop owner) {
        return jdbc.sql("SELECT count(*) FROM payments.payment_order WHERE merchant_id = ?")
                .params(owner.id()).query(Long.class).single();
    }

    private long allOrders() {
        return jdbc.sql("SELECT count(*) FROM payments.payment_order").query(Long.class).single();
    }
}
