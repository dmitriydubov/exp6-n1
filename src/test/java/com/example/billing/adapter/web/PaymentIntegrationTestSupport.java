package com.example.billing.adapter.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Shared mutable UTC Clock and programmable HTTP gateway stub for integration tests.
 */
final class PaymentIntegrationTestSupport {

    static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");
    static final String DEFAULT_SECRET = "local-dev-secret";

    private PaymentIntegrationTestSupport() {
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current = new AtomicReference<>(T0);

        void set(Instant instant) {
            current.set(instant);
        }

        void reset() {
            current.set(T0);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    record StubRequest(String method, String path, String query, String contentType, String idempotencyKey, String body) {
    }

    record StubReply(int status, String body, long delayMillis) {
        static StubReply ok(int status, String body) {
            return new StubReply(status, body, 0L);
        }
    }

    static final class GatewayStubServer {
        private final HttpServer server;
        private final Queue<StubReply> chargePostQueue = new ConcurrentLinkedQueue<>();
        private final Queue<StubReply> chargeGetQueue = new ConcurrentLinkedQueue<>();
        private final Queue<StubReply> refundPostQueue = new ConcurrentLinkedQueue<>();
        private final Queue<StubReply> refundGetQueue = new ConcurrentLinkedQueue<>();
        private final AtomicReference<Function<StubRequest, StubReply>> customHandler = new AtomicReference<>();
        final List<StubRequest> requests = new CopyOnWriteArrayList<>();

        GatewayStubServer() {
            try {
                this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                this.server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
                this.server.createContext("/", this::handle);
                this.server.start();
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            chargePostQueue.clear();
            chargeGetQueue.clear();
            refundPostQueue.clear();
            refundGetQueue.clear();
            customHandler.set(null);
            requests.clear();
        }

        void setCustomHandler(Function<StubRequest, StubReply> handler) {
            customHandler.set(handler);
        }

        void enqueueChargePost(StubReply... replies) {
            for (StubReply r : replies) {
                chargePostQueue.add(r);
            }
        }

        void enqueueChargeGet(StubReply... replies) {
            for (StubReply r : replies) {
                chargeGetQueue.add(r);
            }
        }

        void enqueueRefundPost(StubReply... replies) {
            for (StubReply r : replies) {
                refundPostQueue.add(r);
            }
        }

        void enqueueRefundGet(StubReply... replies) {
            for (StubReply r : replies) {
                refundGetQueue.add(r);
            }
        }

        private void handle(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            StubRequest req = new StubRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getQuery(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    body);
            requests.add(req);
            StubReply reply = resolveReply(req);
            if (reply.delayMillis() > 0L) {
                try {
                    Thread.sleep(reply.delayMillis());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }

        private StubReply resolveReply(StubRequest req) {
            Function<StubRequest, StubReply> handler = customHandler.get();
            if (handler != null) {
                return handler.apply(req);
            }
            if ("POST".equals(req.method()) && "/v1/charges".equals(req.path())) {
                StubReply next = chargePostQueue.poll();
                return next != null ? next : StubReply.ok(201,
                        "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
            }
            if ("GET".equals(req.method()) && "/v1/charges".equals(req.path())) {
                StubReply next = chargeGetQueue.poll();
                return next != null ? next : StubReply.ok(200,
                        "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
            }
            if ("POST".equals(req.method()) && "/v1/refunds".equals(req.path())) {
                StubReply next = refundPostQueue.poll();
                return next != null ? next : StubReply.ok(201,
                        "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}");
            }
            if ("GET".equals(req.method()) && "/v1/refunds".equals(req.path())) {
                StubReply next = refundGetQueue.poll();
                return next != null ? next : StubReply.ok(200,
                        "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}");
            }
            return StubReply.ok(404, "{}");
        }
    }
}
