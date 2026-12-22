package com.tomato.live.dispatch;

import com.tomato.live.common.error.ApiException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OfferController {

    private final OfferService offers;

    OfferController(OfferService offers) {
        this.offers = offers;
    }

    @GetMapping("/api/riders/{id}/offers")
    Map<String, List<OfferService.Offer>> list(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id) {
        requireSelf(jwt, id);
        return Map.of("offers", offers.open(id));
    }

    @PostMapping("/api/riders/{id}/offers/{offerId}/accept")
    OfferService.Offer accept(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id,
            @PathVariable("offerId") UUID offerId) {
        requireSelf(jwt, id);
        return offers.accept(id, offerId);
    }

    @PostMapping("/api/riders/{id}/offers/{offerId}/reject")
    OfferService.Offer reject(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id,
            @PathVariable("offerId") UUID offerId) {
        requireSelf(jwt, id);
        return offers.reject(id, offerId);
    }

    private static void requireSelf(Jwt jwt, UUID id) {
        if (!id.toString().equals(jwt.getSubject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "These are not your offers");
        }
    }
}
