package com.tomato.live.tracking;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class TrackingController {

    private final TrackingService tracking;

    TrackingController(TrackingService tracking) {
        this.tracking = tracking;
    }

    @GetMapping(path = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter track(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id) {
        return tracking.subscribe(id, UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"));
    }
}
