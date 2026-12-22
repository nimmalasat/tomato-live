package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.tomato.live.location.LocationService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class LocationIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired LocationService locations;
    @Autowired StringRedisTemplate redis;

    private ApiClient api;
    private UUID near;
    private UUID far;
    private String nearToken;
    private String farToken;

    @BeforeEach
    void createRiders() throws Exception {
        redis.delete(List.of(LocationService.GEO_KEY, LocationService.SEEN_KEY)); // test database 1 only
        api = new ApiClient(port);
        String actors = api.post("/api/eval/actors", """
                {"riders":2,"restaurants":0,"customers":0,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""").body();
        near = UUID.fromString(JsonPath.read(actors, "$.riders[0].id"));
        far = UUID.fromString(JsonPath.read(actors, "$.riders[1].id"));
        nearToken = JsonPath.read(actors, "$.riders[0].token");
        farToken = JsonPath.read(actors, "$.riders[1].token");
    }

    private int ping(UUID id, String token, double lat) throws Exception {
        return api.post("/api/riders/" + id + "/location",
                "{\"lat\":" + lat + ",\"lng\":77.5946}", token, null).statusCode();
    }

    private List<UUID> search() {
        return locations.nearest(12.9716, 77.5946, 5, 10).stream()
                .map(LocationService.Nearby::riderId).toList();
    }

    @Test
    void findsRidersNearestFirst() throws Exception {
        assertThat(ping(far, farToken, 12.9916)).isEqualTo(200);
        assertThat(ping(near, nearToken, 12.9720)).isEqualTo(200);
        assertThat(search()).containsExactly(near, far);
    }

    @Test
    void rejectsOtherRidersAndBadCoordinates() throws Exception {
        assertThat(ping(near, farToken, 12.97)).isEqualTo(403);
        assertThat(ping(near, nearToken, 120.0)).isEqualTo(400);
        assertThat(search()).isEmpty();
    }

    @Test
    void silentRidersGoOffline() throws Exception {
        ping(near, nearToken, 12.9720);
        redis.opsForZSet().add(LocationService.SEEN_KEY, near.toString(), System.currentTimeMillis() - 61_000);

        assertThat(search()).isEmpty();
        locations.removeOfflineRiders();
        assertThat(redis.opsForZSet().score(LocationService.GEO_KEY, near.toString())).isNull();
    }
}
