package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DocsIntegrationTest {

    @Value("${local.server.port}") int port;

    @Test
    void docsOpensSwaggerUiWithoutAToken() throws Exception {
        var api = new ApiClient(port);
        assertThat(api.get("/", null).statusCode()).isEqualTo(200);
        assertThat(api.get("/index.html", null).statusCode()).isEqualTo(200);
        assertThat(api.get("/demo-assets/demo.css", null).statusCode()).isEqualTo(200);
        assertThat(api.get("/demo-assets/demo.js", null).statusCode()).isEqualTo(200);
        assertThat(api.get("/demo-assets/favicon.svg", null).statusCode()).isEqualTo(200);
        assertThat(api.get("/api/auth/me", null).statusCode()).isEqualTo(401);
        assertThat(api.post("/", "{}").statusCode()).isEqualTo(401);
        assertThat(api.post("/demo-assets/demo.js", "{}").statusCode()).isEqualTo(401);
        var head = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/"))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(head.statusCode()).isEqualTo(401);
        var docs = api.get("/docs", null);
        assertThat(docs.statusCode()).isEqualTo(302);
        String location = docs.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("/swagger-ui/index.html");
        assertThat(api.get("/swagger-ui/index.html", null).statusCode()).isEqualTo(200);
    }

    @Test
    void specListsTheContractEndpoints() throws Exception {
        var spec = new ApiClient(port).get("/v3/api-docs", null);
        assertThat(spec.statusCode()).isEqualTo(200);
        Map<String, Object> paths = JsonPath.read(spec.body(), "$.paths");
        assertThat(paths).containsKeys("/api/orders", "/api/orders/{id}", "/api/orders/{id}/status",
                "/api/orders/{id}/track", "/api/riders/{id}/location",
                "/api/riders/{id}/offers/{offerId}/accept", "/api/payments/webhook", "/api/support/ask");
    }
}
