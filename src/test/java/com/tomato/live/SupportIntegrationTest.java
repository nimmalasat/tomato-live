package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A local fake stands in for Gemini, so the tool loop is tested without a key or network. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SupportIntegrationTest {

    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static final HttpServer FAKE = startFake();

    @Value("${local.server.port}") int port;

    @DynamicPropertySource
    static void pointAtTheFake(DynamicPropertyRegistry registry) {
        registry.add("app.ai.api-key", () -> "fake-key");
        registry.add("app.ai.base-url", () -> "http://localhost:" + FAKE.getAddress().getPort());
    }

    @AfterAll
    static void stopFake() {
        FAKE.stop(0);
    }

    private static HttpServer startFake() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                REQUESTS.add(body);
                String part = body.contains("functionResponse")
                        ? "{\"text\":\"Your order has been placed.\"}"
                        : "{\"functionCall\":{\"name\":\"getOrderDetails\",\"id\":\"c1\",\"args\":{}},"
                                + "\"thoughtSignature\":\"sig-123\"}";
                byte[] reply = ("{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[" + part + "]}}]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void answersThroughToolsAndProtectsOtherCustomers() throws Exception {
        var api = new ApiClient(port);
        String actors = api.post("/api/eval/actors", """
                {"riders":0,"restaurants":1,"customers":2,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""").body();
        String customer = JsonPath.read(actors, "$.customers[0].token");
        String stranger = JsonPath.read(actors, "$.customers[1].token");
        String restaurantId = JsonPath.read(actors, "$.restaurants[0].id");
        String order = api.post("/api/orders", """
                {"restaurant_id":"%s","items":[{"name":"Dosa","quantity":1,"price":100.00}]}"""
                .formatted(restaurantId), customer, UUID.randomUUID().toString()).body();
        String question = "{\"order_id\":\"%s\",\"question\":\"Where is my order?\"}"
                .formatted(JsonPath.<String>read(order, "$.id"));

        var response = api.post("/api/support/ask", question, customer, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"source\":\"ai\"", "\"status\":\"PLACED\"", "getOrderDetails");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.get(1)).contains("sig-123", "functionResponse", "PLACED");

        assertThat(api.post("/api/support/ask", question, stranger, null).statusCode()).isEqualTo(404);
        assertThat(REQUESTS).hasSize(2); // no data reached the model for the stranger
    }
}
