package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PaymentIntegrationTest {

    private static final String PATH = "/api/payments/webhook";

    @Value("${local.server.port}") int port;
    @Value("${app.payment.webhook-secret}") String secret;

    private ApiClient api;
    private String customer;
    private String orderId;

    @BeforeEach
    void createOrder() throws Exception {
        api = new ApiClient(port);
        String actors = api.post("/api/eval/actors", """
                {"riders":0,"restaurants":1,"customers":1,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""").body();
        customer = JsonPath.read(actors, "$.customers[0].token");
        String restaurantId = JsonPath.read(actors, "$.restaurants[0].id");
        String order = api.post("/api/orders", """
                {"restaurant_id":"%s","items":[{"name":"Dosa","quantity":2,"price":125.00}]}"""
                .formatted(restaurantId), customer, UUID.randomUUID().toString()).body();
        orderId = JsonPath.read(order, "$.id");
    }

    private String event(String amount) {
        return """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":%s}}"""
                .formatted(UUID.randomUUID(), orderId, amount);
    }

    private String sign(String body, long time, String key) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((time + "." + body).getBytes(StandardCharsets.UTF_8));
        return "t=" + time + ",v1=" + HexFormat.of().formatHex(digest);
    }

    private String paymentStatus() throws Exception {
        return JsonPath.read(api.get("/api/orders/" + orderId, customer).body(), "$.payment_status");
    }

    @Test
    void rejectsForgedModifiedStaleAndWrongAmount() throws Exception {
        String body = event("250.00");
        long now = Instant.now().getEpochSecond();

        assertThat(api.postSigned(PATH, body, sign(body, now, "wrong-secret")).statusCode()).isEqualTo(401);
        assertThat(api.postSigned(PATH, body.replace("250.00", "1.00"), sign(body, now, secret)).statusCode())
                .isEqualTo(401);
        assertThat(api.postSigned(PATH, body, sign(body, now - 600, secret)).statusCode()).isEqualTo(401);
        assertThat(api.postSigned(PATH, body, "rubbish").statusCode()).isEqualTo(401);
        String cheap = event("1.00");
        assertThat(api.postSigned(PATH, cheap, sign(cheap, now, secret)).statusCode()).isEqualTo(422);
        assertThat(paymentStatus()).isEqualTo("PENDING");
    }

    @Test
    void marksTheOrderPaid() throws Exception {
        String body = event("250.00");
        var response = api.postSigned(PATH, body, sign(body, Instant.now().getEpochSecond(), secret));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(paymentStatus()).isEqualTo("PAID");
    }

    @Test
    void parallelReplaysAreProcessedOnce() throws Exception {
        String body = event("250.00");
        String signature = sign(body, Instant.now().getEpochSecond(), secret);
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> api.postSigned(PATH, body, signature));
        }
        List<Integer> statuses = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var future : executor.invokeAll(calls)) {
                statuses.add(future.get().statusCode());
            }
        }
        assertThat(statuses).containsOnly(200, 409);
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
    }
}
