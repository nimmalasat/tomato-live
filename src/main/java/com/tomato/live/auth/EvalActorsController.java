package com.tomato.live.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.customer.Customer;
import com.tomato.live.customer.CustomerRepository;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Test hook from the problem statement. The bean does not exist unless the flag is on. */
@RestController
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
public class EvalActorsController {

    record Point(@NotNull @DecimalMin("-89") @DecimalMax("89") Double lat,
            @NotNull @DecimalMin("-179") @DecimalMax("179") Double lng) {
    }

    record Request(@NotNull @Min(0) @Max(1000) Integer riders,
            @NotNull @Min(0) @Max(200) Integer restaurants,
            @NotNull @Min(0) @Max(1000) Integer customers,
            @NotNull @Valid Point near,
            @JsonProperty("rider_capacity") @NotNull @Min(1) @Max(10) Integer riderCapacity) {
    }

    record RiderActor(UUID id, String token, int capacity) {
    }

    record Actor(UUID id, String token) {
    }

    record Response(List<RiderActor> riders, List<Actor> restaurants, List<Actor> customers) {
    }

    /** Eval users only ever use their token. No password matches this value. */
    private static final String NO_PASSWORD = "!";

    private final UserRepository users;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final TokenService tokens;

    EvalActorsController(UserRepository users, CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository, RiderRepository riderRepository, TokenService tokens) {
        this.users = users;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.tokens = tokens;
    }

    @SecurityRequirements // public: no bearer token
    @PostMapping("/api/eval/actors")
    @Transactional
    public Response create(@Valid @RequestBody Request request) {
        List<RiderActor> riders = new ArrayList<>();
        for (int i = 0; i < request.riders(); i++) {
            User user = newUser(Role.RIDER);
            riderRepository.save(new Rider(user.getId(), "Eval rider " + i, request.riderCapacity()));
            riders.add(new RiderActor(user.getId(), token(user), request.riderCapacity()));
        }
        List<Actor> restaurants = new ArrayList<>();
        for (int i = 0; i < request.restaurants(); i++) {
            User user = newUser(Role.RESTAURANT);
            restaurantRepository.save(new Restaurant(user.getId(), "Eval restaurant " + i,
                    jitter(request.near().lat()), jitter(request.near().lng()), 15));
            restaurants.add(new Actor(user.getId(), token(user)));
        }
        List<Actor> customers = new ArrayList<>();
        for (int i = 0; i < request.customers(); i++) {
            User user = newUser(Role.CUSTOMER);
            customerRepository.save(new Customer(user.getId(), "Eval customer " + i,
                    jitter(request.near().lat()), jitter(request.near().lng())));
            customers.add(new Actor(user.getId(), token(user)));
        }
        return new Response(riders, restaurants, customers);
    }

    private User newUser(Role role) {
        return users.save(new User(UUID.randomUUID() + "@eval.local", NO_PASSWORD, role));
    }

    private String token(User user) {
        return tokens.issue(user.getId(), user.getRole());
    }

    /** Within roughly 2 km of the requested point. */
    private static double jitter(double value) {
        return value + ThreadLocalRandom.current().nextDouble(-0.018, 0.018);
    }
}
