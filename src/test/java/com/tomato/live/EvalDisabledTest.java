package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.eval.enabled=false")
@ActiveProfiles("test")
class EvalDisabledTest {

    @Value("${local.server.port}") int port;

    @Test
    void evalHookDoesNotExistWhenTheFlagIsOff() throws Exception {
        assertThat(new ApiClient(port).post("/api/eval/actors", "{}").statusCode()).isEqualTo(404);
    }
}
