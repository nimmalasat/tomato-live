package com.tomato.live.support;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Function-calling loop against the Gemini generateContent REST API. */
@Component
class GeminiClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiClient.class);
    private static final String INSTRUCTION = """
            You are Tomato's delivery support assistant. Answer only from tool results about this order.
            Always call getOrderDetails first. Never guess a status, time, location or reason.
            If the data does not say, say that you do not know. Reply in at most three short sentences.""";

    record Reply(String text, List<String> toolsUsed) {
    }

    private final RestClient rest;
    private final SupportTools tools;
    private final String apiKey;
    private final String model;

    GeminiClient(SupportTools tools, @Value("${app.ai.api-key}") String apiKey,
            @Value("${app.ai.model}") String model, @Value("${app.ai.base-url}") String baseUrl) {
        this.tools = tools;
        this.apiKey = apiKey;
        this.model = model;
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.rest = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** Empty when there is no key, the call fails, or the model answered without reading data. */
    Optional<Reply> ask(String question, UUID orderId) {
        if (apiKey.isBlank()) {
            log.info("AI skipped: no API key loaded");
            return Optional.empty();
        }
        try {
            return converse(question, orderId);
        } catch (RuntimeException e) {
            log.warn("AI call failed: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    private Optional<Reply> converse(String question, UUID orderId) {
        List<Object> contents = new ArrayList<>();
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", question))));
        List<String> used = new ArrayList<>();
        var declarations = SupportTools.DESCRIPTIONS.entrySet().stream()
                .map(e -> Map.of("name", e.getKey(), "description", e.getValue())).toList();

        for (int turn = 0; turn < 4; turn++) {
            Map<String, Object> request = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", INSTRUCTION))),
                    "contents", contents,
                    "tools", List.of(Map.of("functionDeclarations", declarations)),
                    // The first turn must call a tool.
                    "toolConfig", Map.of("functionCallingConfig", Map.of("mode", turn == 0 ? "ANY" : "AUTO")));
            Map<String, Object> response = rest.post()
                    .uri("/v1beta/models/{model}:generateContent", model)
                    .header("x-goog-api-key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });

            var candidates = (List<Map<String, Object>>) response.get("candidates");
            var content = (Map<String, Object>) candidates.getFirst().get("content");
            var parts = (List<Map<String, Object>>) content.get("parts");

            List<Object> results = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            for (var part : parts) {
                var call = (Map<String, Object>) part.get("functionCall");
                if (call != null) {
                    String name = (String) call.get("name");
                    used.add(name);
                    Map<String, Object> functionResponse = new LinkedHashMap<>();
                    functionResponse.put("name", name);
                    if (call.get("id") != null) {
                        functionResponse.put("id", call.get("id"));
                    }
                    functionResponse.put("response", Map.of("result", tools.run(name, orderId)));
                    results.add(Map.of("functionResponse", functionResponse));
                } else if (part.get("text") instanceof String value && !Boolean.TRUE.equals(part.get("thought"))) {
                    text.append(value);
                }
            }
            if (results.isEmpty()) {
                if (used.isEmpty() || text.isEmpty()) {
                    log.warn("AI reply unusable: finishReason={}, toolsUsed={}, hasText={}",
                            candidates.getFirst().get("finishReason"), used, !text.isEmpty());
                }
                return used.isEmpty() || text.isEmpty() ? Optional.empty()
                        : Optional.of(new Reply(text.toString().trim(), used));
            }
            // Echo the model turn unchanged: it carries the thought signatures Gemini requires.
            contents.add(content);
            contents.add(Map.of("role", "user", "parts", results));
        }
        log.warn("AI gave no answer within the tool round limit, toolsUsed={}", used);
        return Optional.empty();
    }
}
