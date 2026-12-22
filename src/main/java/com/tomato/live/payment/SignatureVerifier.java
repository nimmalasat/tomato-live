package com.tomato.live.payment;

import com.tomato.live.common.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Header: t=&lt;unix seconds&gt;,v1=&lt;hex HMAC-SHA256(secret, "&lt;t&gt;.&lt;raw body&gt;")&gt; */
@Component
class SignatureVerifier {

    private static final long TOLERANCE_SECONDS = 300;

    private final SecretKeySpec key;

    SignatureVerifier(@Value("${app.payment.webhook-secret}") String secret) {
        if (secret.isBlank()) {
            throw new IllegalStateException("WEBHOOK_SECRET must be set");
        }
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    void verify(String header, byte[] body) {
        if (header == null) {
            throw reject("Missing X-Signature");
        }
        String timestamp = null;
        String signature = null;
        for (String part : header.split(",")) {
            String value = part.trim();
            if (value.startsWith("t=")) {
                timestamp = value.substring(2);
            } else if (value.startsWith("v1=")) {
                signature = value.substring(3);
            }
        }
        if (timestamp == null || signature == null || !timestamp.matches("\\d{1,12}")) {
            throw reject("Malformed X-Signature");
        }
        byte[] given;
        try {
            given = HexFormat.of().parseHex(signature);
        } catch (IllegalArgumentException e) {
            throw reject("Malformed X-Signature");
        }
        // Constant-time comparison, so timing does not reveal how much of a guess was right.
        if (!MessageDigest.isEqual(hmac(timestamp, body), given)) {
            throw reject("Invalid signature");
        }
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > TOLERANCE_SECONDS) {
            throw reject("Signature timestamp is outside the allowed window");
        }
    }

    private byte[] hmac(String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException reject(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, message);
    }
}
