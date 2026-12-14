package com.paygate.api.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Shops and their keys. Only a hash of each key is stored. A plain SHA-256 is enough
 * because the key is 256 random bits: there is nothing to guess, unlike a password.
 */
@Component
class MerchantDirectory {

    /** The key is shown to the person once and never stored. */
    record NewShop(long id, String secretKey) {
    }

    private final JdbcClient jdbc;
    private final SecureRandom random = new SecureRandom();

    MerchantDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    NewShop register(String name) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String key = "sk_test_" + HexFormat.of().formatHex(bytes);
        long id = jdbc.sql("INSERT INTO api.merchant (name, secret_key_hash) VALUES (?, ?) RETURNING id")
                .params(name, hash(key))
                .query(Long.class)
                .single();
        return new NewShop(id, key);
    }

    /** Looks up by the hash, so the key itself is never compared character by character. */
    Optional<Shop> bySecretKey(String key) {
        return jdbc.sql("SELECT id FROM api.merchant WHERE secret_key_hash = ?")
                .params(hash(key))
                .query(Long.class)
                .optional()
                .map(Shop::new);
    }

    private static String hash(String key) {
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
