package com.deliverysl.luxurydelivery.dispatch.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

@Component
@Profile("postgres & dispatch & delivery-proof")
class DeliveryPinCode {
    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKeySpec key;

    DeliveryPinCode(@Value("${app.dispatch.pin-secret:}") String secret) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException ex) {
            throw invalidSecret();
        }
        if (decoded.length < 32) {
            throw invalidSecret();
        }
        key = new SecretKeySpec(decoded, ALGORITHM);
    }

    String forAssignment(UUID assignmentId) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] sum = mac.doFinal(("delivery-pin:v1:" + assignmentId).getBytes(StandardCharsets.US_ASCII));
            int digits = (int) (Integer.toUnsignedLong(ByteBuffer.wrap(sum).getInt()) % 1_000_000);
            return String.format(Locale.ROOT, "%06d", digits);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("No se pudo calcular el PIN de entrega.", ex);
        }
    }

    boolean matches(UUID assignmentId, String submitted) {
        return MessageDigest.isEqual(forAssignment(assignmentId).getBytes(StandardCharsets.US_ASCII),
                submitted.getBytes(StandardCharsets.US_ASCII));
    }

    private static IllegalArgumentException invalidSecret() {
        return new IllegalArgumentException("Configura APP_DISPATCH_PIN_SECRET con al menos 32 bytes en Base64.");
    }
}
