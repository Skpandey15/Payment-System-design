package com.paygate.payments.internal;

import com.paygate.payments.Payments.Order;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {

    private static final String COLUMNS =
            "id, merchant_id, receipt, amount_minor, currency, paid_payment_id, created_at";

    private final JdbcClient jdbc;

    OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts unless the shop already used this receipt. One statement, so two requests
     * at the same moment cannot both insert: the unique key decides.
     */
    Optional<Order> insertUnlessReceiptUsed(UUID id, long merchantId, String receipt, long amountMinor,
                                            String currency) {
        return jdbc.sql("""
                        INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (merchant_id, receipt) DO NOTHING
                        RETURNING\s""" + COLUMNS)
                .params(id, merchantId, receipt, amountMinor, currency)
                .query(OrderRepository::read)
                .optional();
    }

    Order byReceipt(long merchantId, String receipt) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments.payment_order WHERE merchant_id = ? AND receipt = ?")
                .params(merchantId, receipt)
                .query(OrderRepository::read)
                .single();
    }

    /** The shop id is part of the question, so one shop cannot read another's order. */
    Optional<Order> byId(long merchantId, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments.payment_order WHERE merchant_id = ? AND id = ?")
                .params(merchantId, id)
                .query(OrderRepository::read)
                .optional();
    }

    private static Order read(ResultSet row, int number) throws SQLException {
        return new Order(
                row.getObject("id", UUID.class),
                row.getLong("merchant_id"),
                row.getString("receipt"),
                row.getLong("amount_minor"),
                row.getString("currency"),
                row.getObject("paid_payment_id", UUID.class),
                row.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
