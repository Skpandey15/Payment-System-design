// Low-level design of a payment gateway: the core classes in one runnable file.
// Run:  java PaymentLld.java        (Java 25 or later)
// In-memory maps stand in for database tables. Comments say what the real thing is.

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class PaymentLld {

    // ---------------- values ----------------

    enum Method { UPI, CARD, NETBANKING }

    enum Outcome { SUCCESS, DECLINED, NOT_SENT, UNKNOWN }

    enum State {
        CREATED, PROCESSING, REQUIRES_ACTION, AUTHORIZED, CAPTURED, VOIDED, FAILED, UNKNOWN;

        boolean canMoveTo(State next) {
            return switch (this) {
                case CREATED -> next == PROCESSING || next == FAILED;
                case PROCESSING -> next == REQUIRES_ACTION || next == AUTHORIZED
                        || next == CAPTURED || next == FAILED || next == UNKNOWN;
                case REQUIRES_ACTION -> next == AUTHORIZED || next == CAPTURED
                        || next == FAILED || next == UNKNOWN;
                case AUTHORIZED -> next == CAPTURED || next == VOIDED || next == FAILED;
                case UNKNOWN -> next == AUTHORIZED || next == CAPTURED || next == FAILED;
                case CAPTURED, VOIDED, FAILED -> false;
            };
        }
    }

    record PayRequest(String merchantId, String idemKey, String orderId, long amountMinor, Method method) {
        PayRequest {
            if (amountMinor <= 0) throw new IllegalArgumentException("amount must be positive");
        }

        String fingerprint() {                       // real: hash of the request body
            return orderId + "|" + amountMinor + "|" + method;
        }
    }

    static final class ConflictException extends RuntimeException {
        ConflictException(String message) { super(message); }
    }

    // ---------------- payment entity ----------------

    static final class Payment {
        final String id = UUID.randomUUID().toString();
        final PayRequest request;
        private State state = State.CREATED;
        private long refundedMinor;
        volatile PaymentProvider provider;           // saved before the provider is called
        volatile String attemptId;

        Payment(PayRequest request) { this.request = request; }

        synchronized State state() { return state; }

        // real: UPDATE payment SET state = :to WHERE id = :id AND state = :from
        synchronized boolean move(State from, State to) {
            if (state != from) return false;
            if (!from.canMoveTo(to)) throw new IllegalStateException(from + " -> " + to);
            state = to;
            return true;
        }

        // real: one UPDATE with "refunded_minor + :amt <= amount_minor" in the WHERE
        synchronized boolean reserveRefund(long amount) {
            if (state != State.CAPTURED || amount <= 0
                    || amount > request.amountMinor() - refundedMinor) return false;
            refundedMinor += amount;
            return true;
        }
    }

    static final class PaymentRepository {
        private final Map<String, Payment> rows = new ConcurrentHashMap<>();
        void save(Payment p) { rows.put(p.id, p); }
        Payment find(String id) { return rows.get(id); }
    }

    // ---------------- idempotency ----------------

    sealed interface Claim {
        record Owner() implements Claim {}
        record Replay(String paymentId) implements Claim {}
        record InProgress() implements Claim {}
        record Mismatch() implements Claim {}
    }

    static final class IdempotencyStore {
        private record Row(String fingerprint, String paymentId) {}
        private final Map<String, Row> rows = new ConcurrentHashMap<>();   // real: unique key in the DB

        Claim claim(String key, String fingerprint) {
            Row old = rows.putIfAbsent(key, new Row(fingerprint, null));
            if (old == null) return new Claim.Owner();
            if (!old.fingerprint().equals(fingerprint)) return new Claim.Mismatch();
            return old.paymentId() == null ? new Claim.InProgress() : new Claim.Replay(old.paymentId());
        }

        void complete(String key, String paymentId) {
            rows.computeIfPresent(key, (k, row) -> new Row(row.fingerprint(), paymentId));
        }
    }

    // ---------------- providers: Strategy + Adapter ----------------

    interface PaymentProvider {
        String name();
        boolean supports(Method method);
        Outcome charge(String attemptId, long amountMinor);
        Outcome status(String attemptId);
    }

    static final class CircuitBreaker {
        private final int threshold;
        private final Duration coolDown;
        private final Clock clock;
        private int failures;
        private Instant openedAt;                    // null means closed
        private boolean trialRunning;

        CircuitBreaker(int threshold, Duration coolDown, Clock clock) {
            this.threshold = threshold;
            this.coolDown = coolDown;
            this.clock = clock;
        }

        synchronized boolean tryAcquire() {
            if (openedAt == null) return true;                                   // closed
            if (trialRunning || clock.instant().isBefore(openedAt.plus(coolDown))) return false;  // open
            trialRunning = true;                                                 // half-open
            return true;
        }

        synchronized void success() { failures = 0; openedAt = null; trialRunning = false; }

        synchronized void failure() {
            trialRunning = false;
            if (++failures >= threshold) openedAt = clock.instant();
        }
    }

    static final class ProviderRouter {
        private final List<PaymentProvider> providers;          // in order of preference
        private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();

        ProviderRouter(List<PaymentProvider> providers) { this.providers = providers; }

        Outcome charge(Payment payment) {
            for (PaymentProvider p : providers) {
                if (!p.supports(payment.request.method())) continue;
                CircuitBreaker breaker = breakers.computeIfAbsent(p.name(),
                        n -> new CircuitBreaker(3, Duration.ofSeconds(30), Clock.systemUTC()));
                if (!breaker.tryAcquire()) continue;

                payment.provider = p;
                payment.attemptId = payment.id + "-" + p.name();
                Outcome outcome;
                try {
                    outcome = p.charge(payment.attemptId, payment.request.amountMinor());
                } catch (RuntimeException e) {
                    outcome = Outcome.UNKNOWN;      // we cannot know if money moved
                }
                if (outcome == Outcome.NOT_SENT || outcome == Outcome.UNKNOWN) breaker.failure();
                else breaker.success();             // a decline means the provider is healthy

                if (outcome != Outcome.NOT_SENT) return outcome;   // fail over ONLY if never sent
            }
            return Outcome.NOT_SENT;
        }
    }

    // ---------------- events and ledger: Observer + Outbox ----------------

    record PaymentEvent(String eventId, String paymentId, String merchantId, long amountMinor) {}

    interface PaymentListener { void on(PaymentEvent event); }

    record Entry(String account, long amountMinor) {}           // debit +, credit -

    static final class Ledger {
        private final Set<String> postedEvents = new HashSet<>();
        private final List<Entry> entries = new ArrayList<>();

        synchronized boolean post(String eventId, List<Entry> lines) {
            if (lines.stream().mapToLong(Entry::amountMinor).sum() != 0)
                throw new IllegalArgumentException("entries must add up to zero");
            if (!postedEvents.add(eventId)) return false;       // same event again: ignore
            entries.addAll(lines);
            return true;
        }

        synchronized long balance(String account) {
            return entries.stream().filter(e -> e.account().equals(account))
                    .mapToLong(Entry::amountMinor).sum();
        }
    }

    static final class LedgerPoster implements PaymentListener {
        private final Ledger ledger;
        LedgerPoster(Ledger ledger) { this.ledger = ledger; }

        @Override public void on(PaymentEvent e) {
            long fee = e.amountMinor() * 2 / 100;               // example: 2% fee
            long gst = fee * 18 / 100;                          // 18% GST on the fee
            ledger.post(e.eventId(), List.of(
                    new Entry("due-from-bank", e.amountMinor()),
                    new Entry("merchant:" + e.merchantId(), -(e.amountMinor() - fee - gst)),
                    new Entry("fee-income", -fee),
                    new Entry("gst-payable", -gst)));
        }
    }

    // ---------------- the service ----------------

    static final class PaymentService {
        private final IdempotencyStore keys = new IdempotencyStore();
        private final PaymentRepository payments = new PaymentRepository();
        private final ProviderRouter router;
        private final Queue<PaymentEvent> outbox = new ConcurrentLinkedQueue<>();   // real: outbox table

        PaymentService(ProviderRouter router) { this.router = router; }

        Payment pay(PayRequest request) {
            String key = request.merchantId() + ":" + request.idemKey();
            return switch (keys.claim(key, request.fingerprint())) {
                case Claim.Owner _ -> process(key, request);
                case Claim.Replay(String paymentId) -> payments.find(paymentId);
                case Claim.InProgress _ -> throw new ConflictException("409 still in progress");
                case Claim.Mismatch _ -> throw new ConflictException("422 same key, different request");
            };
        }

        private Payment process(String key, PayRequest request) {
            Payment payment = new Payment(request);
            payments.save(payment);                             // commit, then call the provider
            payment.move(State.CREATED, State.PROCESSING);
            apply(payment, State.PROCESSING, router.charge(payment));
            keys.complete(key, payment.id);
            return payment;
        }

        // called for timeouts, by a scheduled job or a provider callback
        void resolve(Payment payment) {
            if (payment.state() == State.UNKNOWN)
                apply(payment, State.UNKNOWN, payment.provider.status(payment.attemptId));
        }

        private void apply(Payment payment, State from, Outcome outcome) {
            State next = switch (outcome) {
                case SUCCESS -> State.CAPTURED;
                case DECLINED, NOT_SENT -> State.FAILED;
                case UNKNOWN -> State.UNKNOWN;
            };
            if (next == from) return;
            // real: the state change and the outbox row are ONE database commit
            if (payment.move(from, next) && next == State.CAPTURED) {
                outbox.add(new PaymentEvent("captured-" + payment.id, payment.id,
                        payment.request.merchantId(), payment.request.amountMinor()));
            }
        }

        void relay(List<PaymentListener> listeners) {           // real: publish to Kafka
            for (PaymentEvent e; (e = outbox.peek()) != null; outbox.remove()) {
                for (PaymentListener listener : listeners) listener.on(e);
            }
        }
    }

    // ---------------- demo and self-checks ----------------

    static final class FakeProvider implements PaymentProvider {
        private final String name;
        final AtomicInteger calls = new AtomicInteger();
        volatile Outcome next = Outcome.SUCCESS;

        FakeProvider(String name) { this.name = name; }
        public String name() { return name; }
        public boolean supports(Method method) { return true; }

        public Outcome charge(String attemptId, long amountMinor) {
            calls.incrementAndGet();
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return next;
        }

        public Outcome status(String attemptId) { return Outcome.SUCCESS; }
    }

    static int failedChecks;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + what);
        if (!ok) failedChecks++;
    }

    static PayRequest request(String key, long amount) {
        return new PayRequest("m1", key, "order-" + key, amount, Method.UPI);
    }

    public static void main(String[] args) {
        var bankA = new FakeProvider("bankA");
        var bankB = new FakeProvider("bankB");
        var service = new PaymentService(new ProviderRouter(List.of(bankA, bankB)));
        var ledger = new Ledger();
        List<PaymentListener> listeners = List.of(new LedgerPoster(ledger));

        Payment first = service.pay(request("k1", 100_000));
        service.relay(listeners);
        check(first.state() == State.CAPTURED, "happy path is captured");
        check(ledger.balance("merchant:m1") == -97_640, "merchant is owed Rs 976.40");

        Payment again = service.pay(request("k1", 100_000));
        check(again == first && bankA.calls.get() == 1, "retry with same key does not charge again");

        try {
            service.pay(request("k1", 999));
            check(false, "same key, different amount is rejected");
        } catch (ConflictException e) {
            check(e.getMessage().startsWith("422"), "same key, different amount is rejected");
        }

        int before = bankA.calls.get() + bankB.calls.get();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) pool.submit(() -> service.pay(request("k2", 500)));
        }
        check(bankA.calls.get() + bankB.calls.get() == before + 1, "50 threads, one key: one charge");

        bankA.next = Outcome.UNKNOWN;                           // timeout
        int bCalls = bankB.calls.get();
        Payment slow = service.pay(request("k3", 700));
        check(slow.state() == State.UNKNOWN && bankB.calls.get() == bCalls, "timeout: UNKNOWN, no failover");
        service.resolve(slow);
        check(slow.state() == State.CAPTURED, "status check settles it");

        bankA.next = Outcome.NOT_SENT;                          // bank A is down
        Payment moved = service.pay(request("k4", 800));
        check(moved.state() == State.CAPTURED && moved.provider == bankB, "never sent: fails over to bank B");

        service.pay(request("k5", 800));                        // third failure in a row for bank A
        int aCalls = bankA.calls.get();
        service.pay(request("k6", 800));
        check(bankA.calls.get() == aCalls, "breaker is open: bank A is not called");

        var refunded = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) pool.submit(() -> {
                if (first.reserveRefund(30_000)) refunded.incrementAndGet();
            });
        }
        check(refunded.get() == 3, "10 refunds of Rs 300 on Rs 1,000: only 3 allowed");

        System.out.println(failedChecks == 0 ? "All checks passed" : failedChecks + " checks FAILED");
        if (failedChecks != 0) System.exit(1);
    }
}
