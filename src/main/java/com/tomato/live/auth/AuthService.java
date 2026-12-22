package com.tomato.live.auth;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.customer.Customer;
import com.tomato.live.customer.CustomerRepository;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {

    private final UserRepository users;
    private final CustomerRepository customers;
    private final RestaurantRepository restaurants;
    private final RiderRepository riders;
    private final PasswordEncoder encoder;
    private final TokenService tokens;
    private final String dummyHash;

    AuthService(UserRepository users, CustomerRepository customers, RestaurantRepository restaurants,
            RiderRepository riders, PasswordEncoder encoder, TokenService tokens) {
        this.users = users;
        this.customers = customers;
        this.restaurants = restaurants;
        this.riders = riders;
        this.encoder = encoder;
        this.tokens = tokens;
        this.dummyHash = encoder.encode("dummy-password");
    }

    /** One transaction: a user is never saved without its profile. */
    @Transactional
    AuthDtos.AuthResponse register(AuthDtos.RegisterRequest r) {
        if (r.role() == Role.ADMIN) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ADMIN cannot be registered");
        }
        if (r.role() == Role.RESTAURANT && (r.lat() == null || r.lng() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A restaurant needs lat and lng");
        }
        if (r.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Password is longer than 72 bytes");
        }
        User user;
        try {
            user = users.saveAndFlush(new User(normalise(r.email()), encoder.encode(r.password()), r.role()));
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "Email is already registered");
        }
        switch (r.role()) {
            case CUSTOMER -> customers.save(new Customer(user.getId(), r.name(), r.lat(), r.lng()));
            case RESTAURANT -> restaurants.save(new Restaurant(user.getId(), r.name(), r.lat(), r.lng(),
                    r.prepMinutes() == null ? 15 : r.prepMinutes()));
            case RIDER -> riders.save(new Rider(user.getId(), r.name(),
                    r.capacity() == null ? 2 : r.capacity()));
            case ADMIN -> throw new IllegalStateException("Rejected above");
        }
        return respond(user);
    }

    AuthDtos.AuthResponse login(AuthDtos.LoginRequest r) {
        User user = users.findByEmail(normalise(r.email())).orElse(null);
        // Always run BCrypt, so response time does not reveal which emails exist.
        boolean matches = encoder.matches(r.password(), user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Wrong email or password");
        }
        return respond(user);
    }

    private AuthDtos.AuthResponse respond(User user) {
        return new AuthDtos.AuthResponse(user.getId(), user.getRole(), tokens.issue(user.getId(), user.getRole()));
    }

    static String normalise(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
