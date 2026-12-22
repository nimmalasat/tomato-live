package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.OrderReader;
import com.tomato.live.order.OrderTimeline;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SupportController {

    /** Without order_id the customer's latest order is used. */
    record Ask(@JsonProperty("order_id") UUID orderId, @NotBlank @Size(max = 500) String question) {
    }

    private final OrderReader orders;
    private final OrderTimeline timeline;
    private final SupportTools tools;
    private final GeminiClient gemini;

    SupportController(OrderReader orders, OrderTimeline timeline, SupportTools tools, GeminiClient gemini) {
        this.orders = orders;
        this.timeline = timeline;
        this.tools = tools;
        this.gemini = gemini;
    }

    @PostMapping("/api/support/ask")
    Map<String, Object> ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Ask request) {
        UUID userId = UUID.fromString(jwt.getSubject());
        boolean admin = "ADMIN".equals(jwt.getClaimAsString("role"));
        UUID orderId = request.orderId() != null ? request.orderId()
                : timeline.latestOrderOf(userId).orElseThrow(SupportController::notFound);
        orders.find(orderId)
                .filter(f -> admin || userId.equals(f.customerId()))
                .orElseThrow(SupportController::notFound);

        var reply = gemini.ask(request.question(), orderId);
        String status = orders.find(orderId).orElseThrow().status();
        Long eta = tools.etaSeconds(orderId);
        List<String> reasons = tools.delayReasons(orderId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("answer", reply.map(GeminiClient.Reply::text).orElseGet(() -> template(status, eta, reasons)));
        // These come straight from the database, whatever the answer text says.
        body.put("order_id", orderId);
        body.put("status", status);
        body.put("eta_seconds", eta);
        body.put("delay_reasons", reasons);
        body.put("source", reply.isPresent() ? "ai" : "template");
        body.put("tools_used", reply.map(GeminiClient.Reply::toolsUsed).orElse(List.of()));
        return body;
    }

    /** Operations view: how often each delay reason appeared in the last 24 hours (newest 500 orders). */
    @GetMapping("/api/admin/delays")
    Map<String, Integer> delays() {
        Map<String, Integer> counts = new TreeMap<>();
        for (UUID id : timeline.recentOrders(500)) {
            tools.delayReasons(id).forEach(reason -> counts.merge(reason, 1, Integer::sum));
        }
        return counts;
    }

    private static String template(String status, Long eta, List<String> reasons) {
        String answer = "Your order status is " + status + ".";
        if (eta != null) {
            answer += " Estimated delivery in about " + Math.max(1, Math.round(eta / 60.0)) + " minutes.";
        }
        if (!reasons.isEmpty()) {
            answer += " Recorded delay reasons: " + String.join(", ", reasons) + ".";
        }
        return answer;
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "Order not found");
    }
}
