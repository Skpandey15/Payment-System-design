package com.paygate.payments.internal;

import com.paygate.payments.Payments.Order;
import com.paygate.payments.Payments;
import com.paygate.shared.DomainException;
import com.paygate.shared.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class PaymentService implements Payments {

    private final OrderRepository orders;

    PaymentService(OrderRepository orders) {
        this.orders = orders;
    }

    @Override
    public Created createOrder(long merchantId, String receipt, long amountMinor, String currency) {
        Optional<Order> inserted =
                orders.insertUnlessReceiptUsed(UUID.randomUUID(), merchantId, receipt, amountMinor, currency);
        if (inserted.isPresent()) {
            return new Created(inserted.get(), true);
        }
        Order existing = orders.byReceipt(merchantId, receipt);
        if (existing.amountMinor() != amountMinor || !existing.currency().equals(currency)) {
            throw new DomainException(ErrorCode.RECEIPT_CONFLICT,
                    "This receipt already has an order with another amount or currency");
        }
        return new Created(existing, false);
    }

    @Override
    public Optional<Order> order(long merchantId, UUID orderId) {
        return orders.byId(merchantId, orderId);
    }
}
