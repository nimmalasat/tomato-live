package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AuthIntegrationTest {

    @Value("${local.server.port}") int port;

    private static String customer(String email, String role) {
        return """
                {"email":"%s","password":"secret-pass-1","role":"%s","name":"Asha"}""".formatted(email, role);
    }

    private static String unique() {
        return UUID.randomUUID() + "@test.local";
    }

    @Test
    void registerLoginAndUseTheToken() throws Exception {
        var api = new ApiClient(port);
        String email = unique();
        assertThat(api.post("/api/auth/register", customer(email, "CUSTOMER")).statusCode()).isEqualTo(201);

        var login = api.post("/api/auth/login",
                "{\"email\":\"%s\",\"password\":\"secret-pass-1\"}".formatted(email.toUpperCase()));
        assertThat(login.statusCode()).isEqualTo(200);
        String token = JsonPath.read(login.body(), "$.token");

        var me = api.get("/api/auth/me", token);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("CUSTOMER");
        assertThat(api.get("/api/admin/ping", token).statusCode()).isEqualTo(403);
    }

    @Test
    void rejectsBadRequests() throws Exception {
        var api = new ApiClient(port);
        String email = unique();
        api.post("/api/auth/register", customer(email, "CUSTOMER"));

        assertThat(api.post("/api/auth/register", customer(email, "CUSTOMER")).statusCode()).isEqualTo(409);
        assertThat(api.post("/api/auth/register", customer(unique(), "ADMIN")).statusCode()).isEqualTo(400);
        assertThat(api.post("/api/auth/register", customer("not-an-email", "CUSTOMER")).statusCode())
                .isEqualTo(400);
        assertThat(api.post("/api/auth/login",
                "{\"email\":\"%s\",\"password\":\"wrong-password\"}".formatted(email)).statusCode())
                .isEqualTo(401);
        assertThat(api.get("/api/auth/me", null).statusCode()).isEqualTo(401);
        assertThat(api.get("/api/auth/me", "not.a.token").statusCode()).isEqualTo(401);
    }

    @Test
    void evalHookCreatesActorsWithWorkingTokens() throws Exception {
        var api = new ApiClient(port);
        var response = api.post("/api/eval/actors", """
                {"riders":3,"restaurants":2,"customers":2,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}""");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<Integer>read(response.body(), "$.riders.length()")).isEqualTo(3);
        assertThat(JsonPath.<Integer>read(response.body(), "$.riders[0].capacity")).isEqualTo(2);
        String token = JsonPath.read(response.body(), "$.riders[0].token");
        assertThat(api.get("/api/auth/me", token).body()).contains("RIDER");
    }
}
