package org.solarframework.payment.paypal;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.solarframework.payment.IPaymentProvider;
import org.solarframework.payment.PaymentException;
import org.solarframework.payment.PaymentOrder;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// PayPal's Orders and Payments REST calls. A plain object: the host chooses the address, sandbox or live.
public class PayPalProvider implements IPaymentProvider {
    public static final String SANDBOX = "https://api-m.sandbox.paypal.com";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final String baseUrl;
    private final String clientId;
    private final String secret;

    public PayPalProvider(String baseUrl, String clientId, String secret) {
        this.baseUrl = baseUrl;
        this.clientId = clientId;
        this.secret = secret;
    }

    @Override
    public boolean isConfigured() { return !clientId.isBlank() && !secret.isBlank(); }

    @Override
    public PaymentOrder createOrder(BigDecimal amount, String currency, String description, String returnUrl, String cancelUrl) {
        Map<String, Object> order = Map.of("intent", "CAPTURE",
                "purchase_units", List.of(Map.of("description", description, "amount", Map.of("currency_code", currency, "value", amount.toPlainString()))),
                "payment_source", Map.of("paypal", Map.of("experience_context", Map.of("return_url", returnUrl, "cancel_url", cancelUrl, "user_action", "PAY_NOW"))));
        JsonObject answer = post("/v2/checkout/orders", new Gson().toJson(order), UUID.randomUUID().toString());
        for (JsonElement link : answer.getAsJsonArray("links")) {
            String rel = link.getAsJsonObject().get("rel").getAsString();
            if (rel.equals("payer-action") || rel.equals("approve")) return new PaymentOrder(answer.get("id").getAsString(), link.getAsJsonObject().get("href").getAsString());
        }
        throw new PaymentException("PayPal gave no address to approve the order.");
    }

    @Override
    public String capture(String orderId) {
        JsonObject answer = post("/v2/checkout/orders/" + checked(orderId) + "/capture", "{}", "capture-" + orderId);
        JsonObject capture = answer.getAsJsonArray("purchase_units").get(0).getAsJsonObject().getAsJsonObject("payments").getAsJsonArray("captures").get(0).getAsJsonObject();
        if (!capture.get("status").getAsString().equals("COMPLETED")) throw new PaymentException("PayPal did not take the money: " + capture.get("status").getAsString());
        return capture.get("id").getAsString();
    }

    @Override
    public String refund(String paymentId) {
        JsonObject answer = post("/v2/payments/captures/" + checked(paymentId) + "/refund", "{}", "refund-" + paymentId); // the same id each time, so PayPal refunds once
        String status = answer.get("status").getAsString();
        if (!status.equals("COMPLETED") && !status.equals("PENDING")) throw new PaymentException("PayPal did not refund: " + status);
        return answer.get("id").getAsString();
    }

    private static String checked(String id) { // it goes into the address, and may come back from a browser
        if (id == null || !id.matches("[A-Za-z0-9-]+")) throw new PaymentException("That is not a PayPal id.");
        return id;
    }
    private JsonObject post(String path, String body, String requestId) {
        return send(request(path).header("Authorization", "Bearer " + token()).header("Content-Type", "application/json").header("PayPal-Request-Id", requestId).POST(HttpRequest.BodyPublishers.ofString(body)));
    }
    private String token() {
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        return send(request("/v1/oauth2/token").header("Authorization", "Basic " + basic).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))).get("access_token").getAsString();
    }
    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(TIMEOUT);
    }
    private JsonObject send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) throw new PaymentException("PayPal answered " + response.statusCode() + ".");
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (IOException e) {
            throw new PaymentException("PayPal could not be reached.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PaymentException("The call to PayPal was interrupted.", e);
        }
    }
}
