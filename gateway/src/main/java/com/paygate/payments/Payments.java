package com.paygate.payments;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** What the rest of the app may ask of the payments module. */
public interface Payments {

    /** An order as other modules see it. It is paid once paidPaymentId is set. */
    record Order(UUID id, long merchantId, String receipt, long amountMinor, String currency,
                 UUID paidPaymentId, Instant createdAt) {
    }

    /** The order, and whether this call made it or an earlier one with the same receipt did. */
    record Created(Order order, boolean isNew) {
    }

    Created createOrder(long merchantId, String receipt, long amountMinor, String currency);

    /** Empty if there is no such order, or it belongs to another shop. */
    Optional<Order> order(long merchantId, UUID orderId);
}
