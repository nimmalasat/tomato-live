package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.location.LocationService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DispatchIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired DispatchService dispatch;

    private ApiClient api;
    private final List<String> riderIds = new ArrayList<>();
    private final List<String> riderTokens = new ArrayList<>();
    private final List<UUID> orderIds = new ArrayList<>();

    @BeforeEach
    void clean() {
        // Test databases only: leftover jobs and riders would disturb the results.
        jdbc.update("DELETE FROM dispatch_jobs");
        redis.delete(List.of(LocationService.GEO_KEY, LocationService.SEEN_KEY));
        api = new ApiClient(port);
        riderIds.clear();
        riderTokens.clear();
        orderIds.clear();
    }

    /** Creates riders (the first is nearest) and READY orders. */
    private void scenario(int riders, int capacity, int orders) throws Exception {
        String actors = api.post("/api/eval/actors", """
                {"riders":%d,"restaurants":1,"customers":1,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":%d}"""
                .formatted(riders, capacity)).body();
        String restaurantId = JsonPath.read(actors, "$.restaurants[0].id");
        String restaurant = JsonPath.read(actors, "$.restaurants[0].token");
        String customer = JsonPath.read(actors, "$.customers[0].token");
        jdbc.update("UPDATE restaurants SET lat = 12.9716, lng = 77.5946 WHERE user_id = ?",
                UUID.fromString(restaurantId));
        for (int i = 0; i < riders; i++) {
            String id = JsonPath.read(actors, "$.riders[" + i + "].id");
            String token = JsonPath.read(actors, "$.riders[" + i + "].token");
            riderIds.add(id);
            riderTokens.add(token);
            api.post("/api/riders/" + id + "/location",
                    "{\"lat\":" + (12.9720 + i * 0.002) + ",\"lng\":77.5946}", token, null);
        }
        for (int i = 0; i < orders; i++) {
            String order = api.post("/api/orders", """
                    {"restaurant_id":"%s","items":[{"name":"Dosa","quantity":1,"price":100.00}]}"""
                    .formatted(restaurantId), customer, UUID.randomUUID().toString()).body();
            String id = JsonPath.read(order, "$.id");
            orderIds.add(UUID.fromString(id));
            jdbc.update("UPDATE orders SET payment_status = 'PAID' WHERE id = ?", UUID.fromString(id));
            for (String status : List.of("ACCEPTED", "READY")) {
                api.post("/api/orders/" + id + "/status", "{\"status\":\"" + status + "\"}", restaurant, null);
            }
        }
    }

    private void drain() {
        while (dispatch.processNext()) {
            // until no job is due
        }
    }

    private List<Map<String, String>> offers(int rider) throws Exception {
        String body = api.get("/api/riders/" + riderIds.get(rider) + "/offers", riderTokens.get(rider)).body();
        return JsonPath.read(body, "$.offers");
    }

    private int answer(int rider, String offerId, String action) throws Exception {
        return api.post("/api/riders/" + riderIds.get(rider) + "/offers/" + offerId + "/" + action,
                "{}", riderTokens.get(rider), null).statusCode();
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    @Test
    void acceptAssignsTheOrderOnce() throws Exception {
        scenario(1, 2, 1);
        drain();
        String offer = offers(0).getFirst().get("offer_id");

        assertThat(answer(0, offer, "accept")).isEqualTo(200);
        assertThat(answer(0, offer, "accept")).isEqualTo(200);
        UUID rider = UUID.fromString(riderIds.getFirst());
        assertThat(count("SELECT count(*) FROM orders WHERE id = ? AND rider_id = ?", orderIds.getFirst(), rider))
                .isEqualTo(1);
        assertThat(count("SELECT active_orders * 10 + pending_offers FROM riders WHERE user_id = ?", rider))
                .isEqualTo(10);
    }

    @Test
    void lateAcceptIsRefusedAndTheNextRiderIsAsked() throws Exception {
        scenario(2, 1, 1);
        drain();
        String first = offers(0).getFirst().get("offer_id");
        jdbc.update("UPDATE offers SET expires_at = clock_timestamp() - interval '1 second' WHERE id = ?",
                UUID.fromString(first));
        jdbc.update("UPDATE dispatch_jobs SET run_at = clock_timestamp()");

        assertThat(answer(0, first, "accept")).isEqualTo(409);
        drain();
        String second = offers(1).getFirst().get("offer_id");
        assertThat(answer(1, second, "reject")).isEqualTo(200);
        assertThat(count("SELECT pending_offers FROM riders WHERE user_id = ?",
                UUID.fromString(riderIds.get(1)))).isZero();
    }

    @Test
    void parallelWorkersAndAcceptsNeverOverAssign() throws Exception {
        scenario(5, 2, 20);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Object>> workers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                workers.add(Executors.callable(this::drain));
            }
            for (var future : executor.invokeAll(workers)) {
                future.get();
            }
            List<Callable<Integer>> accepts = new ArrayList<>();
            for (int rider = 0; rider < 5; rider++) {
                int r = rider;
                for (var offer : offers(rider)) {
                    accepts.add(() -> answer(r, offer.get("offer_id"), "accept"));
                    accepts.add(() -> answer(r, offer.get("offer_id"), "accept"));
                }
            }
            assertThat(accepts).hasSize(20);
            for (var future : executor.invokeAll(accepts)) {
                assertThat(future.get()).isEqualTo(200);
            }
        }
        jdbc.update("UPDATE dispatch_jobs SET run_at = clock_timestamp()");
        drain(); // everyone is full, so nothing more may be offered

        int assigned = 0;
        for (String id : riderIds) {
            UUID rider = UUID.fromString(id);
            assigned += count("SELECT count(*) FROM orders WHERE rider_id = ?", rider);
            assertThat(count("SELECT count(*) FROM orders WHERE rider_id = ?", rider)).isEqualTo(2);
            assertThat(count("SELECT active_orders FROM riders WHERE user_id = ?", rider)).isEqualTo(2);
            assertThat(count("SELECT pending_offers FROM riders WHERE user_id = ?", rider)).isZero();
        }
        assertThat(assigned).isEqualTo(10);
    }
}
