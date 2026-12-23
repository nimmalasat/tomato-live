package com.tomato.live.payment;

import com.tomato.live.common.error.ApiException;
import java.util.Map;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
class PaymentController {

    private final SignatureVerifier verifier;
    private final PaymentService payments;
    private final ObjectMapper mapper;

    PaymentController(SignatureVerifier verifier, PaymentService payments, ObjectMapper mapper) {
        this.verifier = verifier;
        this.payments = payments;
        this.mapper = mapper;
    }

    /** The body arrives as bytes: the signature covers exactly what was sent. */
    @SecurityRequirements // public: no bearer token
    @PostMapping("/api/payments/webhook")
    Map<String, String> webhook(@RequestHeader(name = "X-Signature", required = false) String signature,
            @RequestBody byte[] body) {
        verifier.verify(signature, body);
        return Map.of("status", payments.process(parse(body)));
    }

    private PaymentEvent parse(byte[] body) {
        PaymentEvent event;
        try {
            event = mapper.readValue(body, PaymentEvent.class);
        } catch (JacksonException e) {
            throw invalid();
        }
        if (event == null || event.id() == null || event.id().isBlank() || event.id().length() > 200
                || event.type() == null || event.type().length() > 100 || event.data() == null
                || event.data().orderId() == null || event.data().amount() == null
                || event.data().amount().abs().precision() - event.data().amount().scale() > 10) {
            throw invalid();
        }
        return event;
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "Invalid payment event");
    }
}
