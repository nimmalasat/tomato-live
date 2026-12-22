package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** Needs a real PostgreSQL (tomato_test) and a real Redis. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FoundationIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Value("${local.server.port}") int port;

    @Test
    void flywayMigratedTheTestDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("tomato_test");
        assertThat(jdbc.queryForObject(
                "SELECT value FROM app_metadata WHERE key = 'schema_phase'", String.class))
                .isEqualTo("foundation");
    }

    @Test
    void redisStoresAndReturnsAValue() {
        redis.opsForValue().set("test:ping", "pong", Duration.ofSeconds(10));
        assertThat(redis.opsForValue().get("test:ping")).isEqualTo("pong");
    }

    @Test
    void healthEndpointReportsDatabaseAndRedisUp() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"db\":{\"status\":\"UP\"", "\"redis\":{\"status\":\"UP\"");
        }
    }
}
