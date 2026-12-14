package com.paygate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The command behind scripts/create-shop.sh. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "paygate.create-shop=Corner shop")
@ExtendWith(OutputCaptureExtension.class)
class CreateShopIT extends IntegrationTest {

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @Test
    void theKeyIsShownOnceWorksAndIsNotStored(CapturedOutput output) {
        var shown = Pattern.compile("secret_key=(sk_test_[0-9a-f]{64})").matcher(output.getAll());
        assertThat(shown.find()).as("a key is printed").isTrue();
        String key = shown.group(1);
        assertThat(shown.find()).as("and only once").isFalse();

        var reply = new Api(port).post("/v1/orders", key,
                "{\"amountMinor\":5000,\"currency\":\"INR\",\"receipt\":\"first\"}");

        assertThat(reply.status()).isEqualTo(201);
        assertThat(jdbc.sql("SELECT secret_key_hash FROM api.merchant WHERE name = 'Corner shop'")
                .query(String.class).list())
                .containsExactly(Api.sha256(key));
    }
}
