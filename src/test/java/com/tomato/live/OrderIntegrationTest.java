package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class OrderIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;

    private ApiClient api;
    private String customer;
    private String otherCustomer;
    private String restaurant;
    private String rider;
    private UUID riderId;
    private String body;

    @BeforeEach
    void createActors() throws Exception {
        api = new ApiClient(port);
        String actors = api.post("/api/eval/actors", """
                {"riders":1,"restaurants":1,"customers":2,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""").body();
        customer = JsonPath.read(actors, "$.customers[0].token");
        otherCustomer = JsonPath.read(actors, "$.customers[1].token");
        restaurant = JsonPath.read(actors, "$.restaurants[0].token");
        rider = JsonPath.read(actors, "$.riders[0].token");
        riderId = UUID.fromString(JsonPath.read(actors, "$.riders[0].id"));
        String restaurantId = JsonPath.read(actors, "$.restaurants[0].id");
        body = """
                {"restaurant_id":"%s","items":[{"name":"Dosa","quantity":2,"price":125.00}]}"""
                .formatted(restaurantId);
    }

    private HttpResponse<String> create(String key, String json) throws Exception {
        return api.post("/api/orders", json, customer, key);
    }

    private int move(String id, String token, String status) throws Exception {
        return api.post("/api/orders/" + id + "/status", "{\"status\":\"" + status + "\"}", token, null)
                .statusCode();
    }

    @Test
    void sameKeyCreatesOneOrderEvenInParallel() throws Exception {
        String key = UUID.randomUUID().toString();
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> create(key, body));
        }
        List<String> ids = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var future : executor.invokeAll(calls)) {
                assertThat(future.get().statusCode()).isEqualTo(201);
                ids.add(JsonPath.read(future.get().body(), "$.id"));
            }
        }
        assertThat(ids).hasSize(10).containsOnly(ids.getFirst());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE idem_key = ?",
                Long.class, key)).isEqualTo(1L);
        assertThat(create(key, body.replace("\"quantity\":2", "\"quantity\":3")).statusCode()).isEqualTo(422);
    }

    @Test
    void followsTheStateMachineAndFreesTheRider() throws Exception {
        var created = create(UUID.randomUUID().toString(), body);
        assertThat(JsonPath.<Number>read(created.body(), "$.total").doubleValue()).isEqualTo(250.0);
        String id = JsonPath.read(created.body(), "$.id");
        UUID orderId = UUID.fromString(id);

        assertThat(move(id, restaurant, "ACCEPTED")).isEqualTo(409); // unpaid
        jdbc.update("UPDATE orders SET payment_status = 'PAID' WHERE id = ?", orderId); // Phase 4 does this
        assertThat(move(id, restaurant, "ACCEPTED")).isEqualTo(200);
        assertThat(move(id, restaurant, "DELIVERED")).isEqualTo(409); // skips states
        assertThat(move(id, customer, "CANCELLED")).isEqualTo(403); // too late for the customer
        assertThat(move(id, restaurant, "READY")).isEqualTo(200);

        // Phase 6 dispatch will do this assignment.
        jdbc.update("UPDATE orders SET rider_id = ? WHERE id = ?", riderId, orderId);
        jdbc.update("UPDATE riders SET active_orders = 1 WHERE user_id = ?", riderId);

        assertThat(move(id, rider, "PICKED_UP")).isEqualTo(200);
        assertThat(move(id, rider, "DELIVERED")).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT active_orders FROM riders WHERE user_id = ?",
                Integer.class, riderId)).isZero();
    }

    @Test
    void strangersCannotSeeAnOrder() throws Exception {
        String id = JsonPath.read(create(UUID.randomUUID().toString(), body).body(), "$.id");
        assertThat(api.get("/api/orders/" + id, customer).statusCode()).isEqualTo(200);
        assertThat(api.get("/api/orders/" + id, otherCustomer).statusCode()).isEqualTo(404);
        assertThat(move(id, otherCustomer, "CANCELLED")).isEqualTo(404);
    }
}
