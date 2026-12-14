package com.paygate.api.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.paygate.payments.Payments.Order;
import com.paygate.payments.Payments;
import com.paygate.shared.DomainException;
import com.paygate.shared.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** POST /v1/orders and GET /v1/orders/{orderId}, as in api/openapi.yaml. */
@RestController
@RequestMapping("/v1/orders")
class OrderController {

    private static final Pattern ORDER_ID = Pattern.compile("ord_[0-9a-f]{32}");

    record CreateOrder(Long amountMinor, String currency, String receipt) {

        /** The limits in the contract. The database checks the same ones again. */
        CreateOrder {
            require(amountMinor != null && amountMinor >= 100 && amountMinor <= 10_000_000,
                    "amountMinor must be a whole number from 100 to 10000000");
            require("INR".equals(currency), "currency must be INR");
            require(receipt != null && !receipt.isEmpty()
                            && receipt.codePointCount(0, receipt.length()) <= 40
                            && receipt.chars().noneMatch(Character::isISOControl),
                    "receipt must be 1 to 40 characters, without control characters");
        }

        private static void require(boolean ok, String detail) {
            if (!ok) {
                throw new DomainException(ErrorCode.INVALID_REQUEST, detail);
            }
        }
    }

    /** "payments" is left out when an order is created, and listed when it is read. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OrderView(String id, String receipt, long amountMinor, String currency, String status,
                     List<Object> payments, Instant createdAt) {

        static OrderView of(Order order, List<Object> payments) {
            return new OrderView("ord_" + order.id().toString().replace("-", ""), order.receipt(),
                    order.amountMinor(), order.currency(),
                    order.paidPaymentId() == null ? "CREATED" : "PAID", payments, order.createdAt());
        }
    }

    private final Payments payments;

    OrderController(Payments payments) {
        this.payments = payments;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<OrderView> create(Shop shop, @RequestBody CreateOrder request) {
        var result = payments.createOrder(shop.id(), request.receipt(), request.amountMinor(), request.currency());
        return ResponseEntity.status(result.isNew() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(OrderView.of(result.order(), null));
    }

    @GetMapping("/{orderId}")
    OrderView read(Shop shop, @PathVariable String orderId) {
        if (ORDER_ID.matcher(orderId).matches()) {
            var order = payments.order(shop.id(), uuid(orderId.substring("ord_".length())));
            if (order.isPresent()) {
                return OrderView.of(order.get(), List.of());   // no payments exist before slice S2
            }
        }
        throw new DomainException(ErrorCode.NOT_FOUND, "No such order");
    }

    private static UUID uuid(String hex) {
        return UUID.fromString(hex.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5"));
    }
}
