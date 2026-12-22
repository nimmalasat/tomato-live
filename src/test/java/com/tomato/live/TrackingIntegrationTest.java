package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TrackingIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;

    private ApiClient api;
    private String actors;
    private String customer;
    private String orderId;

    @BeforeEach
    void createOrder() throws Exception {
        api = new ApiClient(port);
        actors = api.post("/api/eval/actors", """
                {"riders":1,"restaurants":1,"customers":2,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""").body();
        customer = JsonPath.read(actors, "$.customers[0].token");
        String restaurantId = JsonPath.read(actors, "$.restaurants[0].id");
        String order = api.post("/api/orders", """
                {"restaurant_id":"%s","items":[{"name":"Dosa","quantity":1,"price":100.00}],
                 "drop":{"lat":13.0016,"lng":77.5946}}"""
                .formatted(restaurantId), customer, UUID.randomUUID().toString()).body();
        orderId = JsonPath.read(order, "$.id");
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void streamsStatusAndRiderLocation() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders/"
                        + orderId + "/track"))
                .header("Authorization", "Bearer " + customer)
                .build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            assertThat(response.statusCode()).isEqualTo(200);
            var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
            assertThat(next(reader, "snapshot")).contains("PLACED", "eta_seconds");

            UUID riderId = UUID.fromString(JsonPath.read(actors, "$.riders[0].id"));
            String riderToken = JsonPath.read(actors, "$.riders[0].token");
            // Stands in for payment, restaurant actions and dispatch, which have their own tests.
            jdbc.update("UPDATE orders SET status = 'PICKED_UP', rider_id = ? WHERE id = ?",
                    riderId, UUID.fromString(orderId));
            assertThat(next(reader, "status")).contains("PICKED_UP");

            api.post("/api/riders/" + riderId + "/location",
                    "{\"lat\":12.9996,\"lng\":77.5946}", riderToken, null);
            assertThat(next(reader, "location")).contains("12.999");

            jdbc.update("UPDATE orders SET status = 'DELIVERED' WHERE id = ?", UUID.fromString(orderId));
            assertThat(next(reader, "status")).contains("DELIVERED");
            response.body().close();
        }
    }

    @Test
    void strangersCannotTrack() throws Exception {
        String other = JsonPath.read(actors, "$.customers[1].token");
        assertThat(api.get("/api/orders/" + orderId + "/track", other).statusCode()).isEqualTo(404);
    }

    /** Skips to the named event and returns its data line. */
    private static String next(BufferedReader reader, String event) throws Exception {
        String line;
        boolean found = false;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("event:")) {
                found = line.substring(6).trim().equals(event);
            } else if (found && line.startsWith("data:")) {
                return line;
            }
        }
        throw new AssertionError("Stream ended before event " + event);
    }
}
