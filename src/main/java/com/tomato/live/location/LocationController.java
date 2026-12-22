package com.tomato.live.location;

import com.tomato.live.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LocationController {

    /** Redis GEO cannot store latitudes beyond about 85 degrees. */
    record Ping(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    private final LocationService locations;

    LocationController(LocationService locations) {
        this.locations = locations;
    }

    @PostMapping("/api/riders/{id}/location")
    Map<String, Object> ping(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id,
            @Valid @RequestBody Ping ping) {
        if (!id.toString().equals(jwt.getSubject())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only report your own location");
        }
        locations.ping(id, ping.lat(), ping.lng());
        return Map.of("rider_id", id, "online", true);
    }
}
