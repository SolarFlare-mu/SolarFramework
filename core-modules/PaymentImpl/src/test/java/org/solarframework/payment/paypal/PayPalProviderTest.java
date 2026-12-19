package org.solarframework.payment.paypal;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.payment.PaymentException;
import org.solarframework.payment.PaymentOrder;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PayPalProviderTest {
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requests = new ArrayList<>(); // path | Authorization | PayPal-Request-Id | body
    private HttpServer server;
    private PayPalProvider paypal;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(path + "|" + exchange.getRequestHeaders().getFirst("Authorization") + "|" + exchange.getRequestHeaders().getFirst("PayPal-Request-Id") + "|" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String answer = path.equals("/v1/oauth2/token") ? "{\"access_token\":\"T\"}" : answers.get(path);
            byte[] body = (answer == null ? "{\"name\":\"NOT_FOUND\"}" : answer).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer == null ? 404 : 201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        paypal = new PayPalProvider("http://127.0.0.1:" + server.getAddress().getPort(), "id", "secret");
    }
    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void anOrderCarriesTheAmountAndAnswersWhereThePayerApprovesIt() {
        answers.put("/v2/checkout/orders", "{\"id\":\"O1\",\"links\":[{\"rel\":\"self\",\"href\":\"x\"},{\"rel\":\"payer-action\",\"href\":\"https://pay\"}]}");
        assertEquals(new PaymentOrder("O1", "https://pay"), paypal.createOrder(new BigDecimal("10.87"), "USD", "Fee", "http://back", "http://cancel"));
        assertTrue(requests.getFirst().startsWith("/v1/oauth2/token|Basic aWQ6c2VjcmV0|"));
        assertTrue(requests.get(1).contains("|Bearer T|") && requests.get(1).contains("\"value\":\"10.87\""), requests.get(1));
    }
    @Test
    void onlyACompletedCaptureCountsAsPaid() {
        answers.put("/v2/checkout/orders/O1/capture", captured("COMPLETED"));
        assertEquals("C1", paypal.capture("O1"));
        answers.put("/v2/checkout/orders/O2/capture", captured("DECLINED"));
        assertThrows(PaymentException.class, () -> paypal.capture("O2"));
        assertThrows(PaymentException.class, () -> paypal.capture("O3")); // PayPal knows no such order
    }
    @Test
    void aRefundCarriesAFixedRequestIdSoARepeatPaysOnce() {
        answers.put("/v2/payments/captures/C1/refund", "{\"id\":\"R1\",\"status\":\"COMPLETED\"}");
        assertEquals("R1", paypal.refund("C1"));
        assertTrue(requests.getLast().contains("|refund-C1|"), requests.getLast());
    }
    @Test
    void anIdThatCouldChangeTheAddressIsNeverSent() {
        assertThrows(PaymentException.class, () -> paypal.capture("../captures/C1/refund"));
        assertTrue(requests.isEmpty());
    }

    private static String captured(String status) {
        return "{\"purchase_units\":[{\"payments\":{\"captures\":[{\"id\":\"C1\",\"status\":\"" + status + "\"}]}}]}";
    }
}
